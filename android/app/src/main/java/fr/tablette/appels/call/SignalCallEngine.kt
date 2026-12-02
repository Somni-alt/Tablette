package fr.tablette.appels.call

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import fr.tablette.appels.core.AdminLog
import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallEngine
import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallLogRepository
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.MediaGuard
import fr.tablette.appels.core.PromptPlayer
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.RulesEngine
import fr.tablette.appels.core.SIGNAL_PACKAGE
import fr.tablette.appels.core.SettingsRepository
import fr.tablette.appels.core.SignalStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Call engine on top of the official Signal app (hidden behind our screens).
 *
 * Every decision is taken by the pure CallStateMachine; this class feeds it events (child taps,
 * Signal notifications, timers) on the main thread and executes its actions.
 *
 * Rules kept here:
 * - placeCall()/answer() only from the expected state, and only called by the UI on the child's tap
 *   on the green button. Nothing is ever answered automatically.
 * - Camera and microphone (MediaGuard, valid for Signal too) are opened right before Signal is asked
 *   to start or answer, and blocked again on every end, timeout, stop and internal error.
 * - Unknown callers and group calls are declined before our screen rings; a second call is declined.
 *   Every post of a ringing notification is identified again (Signal reuses one notification id for
 *   every ring), and the green tap answers only if Signal's ringing notification is still posted
 *   and still shows the same contact.
 * - During a call, a Signal call notification showing someone else is hung up; Signal's own screens
 *   other than its call screen are not allowed in front (watchdog, with usage access).
 * - No call is placed or answered when Signal cannot be watched (listener not connected) or when our
 *   screen cannot come back after the call (overlay app-op missing). Losing the listener during a
 *   call ends the call after [LISTENER_LOST_MS].
 * - Logs and the call log never contain a phone number, only contact ids. Notification texts are
 *   never logged.
 */
class SignalCallEngine(
    context: Context,
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
    private val rules: RulesEngine,
    private val callLog: CallLogRepository,
    private val mediaGuard: MediaGuard,
    private val prompts: PromptPlayer,
    private val adminLog: AdminLog,
) : CallEngine {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val ringer = Ringer(app)
    private val launcher = SignalLauncher(app)
    private val contactsSync = SignalContactsSync(app)
    private val probe = SignalStatusProbe(app, launcher)

    /** Background work (address book, status). Lives as long as the process. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _state = MutableStateFlow<CallUiState>(CallUiState.Idle)
    override val state: StateFlow<CallUiState> = _state.asStateFlow()

    private val _signal = MutableStateFlow(SignalStatus())
    override val signal: StateFlow<SignalStatus> = _signal.asStateFlow()

    // --- Main thread only ---------------------------------------------------
    private var machine: CallState = CallState.Idle()
    private var started = false
    private var contactsJob: Job? = null
    private val queue = ArrayDeque<CallEvent>()
    private var dispatching = false
    private val timers = mutableListOf<Runnable>()

    /** Signal notifications showing that a call exists (key -> info). */
    private val present = HashMap<String, SignalNotificationInfo>()
    private val intentsByKey = HashMap<String, SignalCallIntents>()

    /** Kind already turned into an event, per key: an update of the same notification is not an event. */
    private val dispatchedKind = HashMap<String, SignalCallKind>()

    /** Caller identified on the last ringing post of each key (contact id, null = unknown/group). */
    private val ringCallerByKey = HashMap<String, String?>()
    private var goneCheck: Runnable? = null
    private var listenerLostCheck: Runnable? = null

    // Chien de garde "Signal devant hors appel".
    private var lastUsageQueryMs = 0L
    private var foregroundPackage: String? = null
    private var foregroundClass: String? = null
    private var signalInFrontSinceMs = 0L
    private var lastWatchdogAdminLogMs = 0L
    private var escapeAttempts = 0
    private var lastEscapeLoggedCallId = -1L

    @Volatile
    private var runtimeError: String? = null

    /** Signal setting that breaks our calls (names hidden, background restricted), or null. */
    @Volatile
    private var configError: String? = null
    private var lastLoggedConfigError: String? = null

    // -----------------------------------------------------------------------
    // CallEngine
    // -----------------------------------------------------------------------

    override fun start() = onMain {
        if (started) return@onMain
        started = true
        safeBlockCapture()
        // Premiere valeur tout de suite : synchronisation du carnet d'adresses au demarrage.
        contactsJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            contacts.contacts.collect { list -> guarded("contacts") { onContactsChanged(list) } }
        }
        SignalNotificationListener.current?.let { resync(it.signalNotifications().filter(SignalNotificationAdapter::mustKeep)) }
        main.removeCallbacks(watchdogTick)
        main.postDelayed(watchdogTick, WATCHDOG_PERIOD_MS)
        main.removeCallbacks(statusTick)
        main.post(statusTick)
        Log.i(TAG, "Signal call engine started")
    }

    override fun stop() = onMain {
        if (!started) return@onMain
        if (machine.isBusy) dispatch(CallEvent.HangUpRequested)
        started = false
        contactsJob?.cancel()
        contactsJob = null
        main.removeCallbacks(watchdogTick)
        main.removeCallbacks(statusTick)
        cancelGoneCheck()
        cancelListenerLostCheck()
        cancelTimers()
        present.clear()
        intentsByKey.clear()
        dispatchedKind.clear()
        ringCallerByKey.clear()
        machine = CallState.Idle(machine.callId)
        publish()
        safeBlockCapture()
        Log.i(TAG, "Signal call engine stopped")
    }

    override fun placeCall(contact: Contact) = onMain {
        if (!started) start()
        if (!machine.isFree) {
            Log.w(TAG, "placeCall ignored: a call is active")
            return@onMain
        }
        val now = System.currentTimeMillis()
        // Contact relu par son id : un objet perime ou modifie est refuse.
        val stored = contacts.findById(contact.id)
        if (stored == null || stored.phoneNumber != contact.phoneNumber) {
            dispatch(CallEvent.Denied(contact, DenyReason.NOT_WHITELISTED, CallDirection.CHILD_TO_CONTACT))
            return@onMain
        }
        val decision = try {
            rules.canChildCall(stored, now)
        } catch (e: Exception) {
            Log.e(TAG, "rules.canChildCall failed", e)
            RuleDecision.Deny(DenyReason.NOT_PERMITTED)
        }
        if (decision is RuleDecision.Deny) {
            Log.i(TAG, "Outgoing call to ${stored.id} denied: ${decision.reason}")
            dispatch(CallEvent.Denied(stored, decision.reason, CallDirection.CHILD_TO_CONTACT))
            return@onMain
        }
        // Sans surveillance de Signal ou sans retour possible a notre ecran : ni camera ni appel.
        cannotWatchCall()?.let { reason ->
            Log.w(TAG, "Outgoing call to ${stored.id} impossible: $reason")
            dispatch(CallEvent.OutgoingImpossible(stored, reason))
            return@onMain
        }
        rules.recordAttempt(stored.id, now)
        dispatch(CallEvent.ChildConfirmedOutgoing(stored))
    }

    override fun answer() = onMain {
        val ringing = machine as? CallState.Incoming
        if (!started || ringing == null) {
            Log.w(TAG, "answer() ignored: no ringing call")
            return@onMain
        }
        val now = System.currentTimeMillis()
        // Contact retire, numero change ou droit retire pendant la sonnerie : refuse.
        val stored = contacts.findById(ringing.contact.id)
        val decision = if (stored == null || stored.phoneNumber != ringing.contact.phoneNumber) {
            RuleDecision.Deny(DenyReason.NOT_WHITELISTED)
        } else {
            try {
                rules.canReceive(stored, now, busy = false)
            } catch (e: Exception) {
                Log.e(TAG, "rules.canReceive failed", e)
                RuleDecision.Deny(DenyReason.NOT_PERMITTED)
            }
        }
        if (decision is RuleDecision.Deny) {
            dispatch(CallEvent.Denied(ringing.contact, decision.reason, CallDirection.CONTACT_TO_CHILD, ringing.key))
            return@onMain
        }
        // La sonnerie de Signal doit etre encore la et montrer encore ce contact au moment de l'appui :
        // l'intention "repondre" de Signal decroche l'appel qui sonne, quel qu'il soit.
        val posted = present[ringing.key]
        val stillThisCaller = posted != null && goneCheck == null &&
            SignalNotifications.classify(posted) == SignalCallKind.INCOMING_RINGING &&
            SignalNotifications.identifyCaller(posted, contacts.contacts.value)?.id == ringing.contact.id
        if (!stillThisCaller) {
            Log.w(TAG, "answer() refused: Signal's ringing notification no longer shows ${ringing.contact.id}")
            dispatch(CallEvent.Denied(ringing.contact, DenyReason.NOT_WHITELISTED, CallDirection.CONTACT_TO_CHILD, ringing.key))
            return@onMain
        }
        cannotWatchCall()?.let { reason ->
            Log.w(TAG, "answer() refused: $reason")
            dispatch(CallEvent.SignalUnavailable(reason))
            return@onMain
        }
        val intents = intentsByKey[ringing.key]
        if (intents == null || (intents.answer == null && intents.fullScreen == null && intents.content == null)) {
            // Aucun moyen de repondre : on n'ouvre pas la camera pour rien.
            dispatch(CallEvent.SignalUnavailable("no answer action"))
            return@onMain
        }
        dispatch(CallEvent.ChildAnswered)
    }

    override fun decline() = onMain { dispatch(CallEvent.ChildDeclined) }

    override fun hangUp() = onMain { dispatch(CallEvent.HangUpRequested) }

    override fun syncContacts() {
        val list = contacts.contacts.value
        background.launch { syncNow(list) }
    }

    override fun refreshStatus() {
        background.launch {
            try {
                _signal.value = probe.compute(contacts.contacts.value, System.currentTimeMillis(), configError ?: runtimeError)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot compute the Signal status", e)
            }
        }
    }

    // -----------------------------------------------------------------------
    // From SignalNotificationListener (main thread)
    // -----------------------------------------------------------------------

    fun onSignalNotificationPosted(sbn: StatusBarNotification) = onMain {
        if (!started) return@onMain
        handlePosted(SignalNotificationAdapter.toInfo(app, sbn), SignalNotificationAdapter.intents(sbn))
    }

    fun onSignalNotificationRemoved(key: String) = onMain {
        if (!started) return@onMain
        forget(key)
    }

    /** [active]: Signal's call or ongoing notifications currently posted. */
    fun onListenerConnected(active: List<StatusBarNotification>) = onMain {
        refreshStatus()
        if (started) resync(active)
        cancelListenerLostCheck()
    }

    fun onListenerDisconnected() = onMain {
        // Plus de visibilite sur Signal : sans reconnexion rapide, l'appel en cours est arrete
        // (la fin d'appel ne serait plus vue, la camera resterait ouverte).
        Log.w(TAG, "Signal notifications not visible any more")
        refreshStatus()
        if (started && machine.isBusy) scheduleListenerLostCheck()
    }

    // -----------------------------------------------------------------------
    // Signal notifications
    // -----------------------------------------------------------------------

    private fun handlePosted(info: SignalNotificationInfo, intents: SignalCallIntents) {
        val list = contacts.contacts.value
        if (!SignalNotifications.isCallRelated(info, list)) {
            forget(info.key)
            return
        }
        present[info.key] = info
        intentsByKey[info.key] = intents
        cancelGoneCheck()
        if (info.isCall) checkSignalConfig(info)
        when (SignalNotifications.classify(info)) {
            SignalCallKind.INCOMING_RINGING -> {
                // Identifie a chaque mise a jour : Signal reutilise le meme identifiant pour chaque sonnerie.
                val caller = SignalNotifications.identifyCaller(info, list)
                if (dispatchedKind[info.key] == SignalCallKind.INCOMING_RINGING && ringCallerByKey[info.key] == caller?.id) return
                dispatchedKind[info.key] = SignalCallKind.INCOMING_RINGING
                ringCallerByKey[info.key] = caller?.id
                onRinging(info, caller)
            }
            SignalCallKind.ONGOING_CALL -> {
                val expected = if (machine.signalMayBeInFront) currentContact(machine)?.first else null
                if (expected != null && SignalNotifications.partyMismatch(info, expected, list)) {
                    // Appel Signal avec quelqu'un d'autre que le contact attendu (ou un groupe) : on coupe.
                    Log.w(TAG, "Signal call does not show ${expected.id}: hanging up")
                    dispatchedKind[info.key] = SignalCallKind.ONGOING_CALL
                    adminLog("appel coupé", "l'appel Signal en cours ne montrait pas le contact attendu")
                    dispatch(CallEvent.HangUpRequested)
                    return
                }
                if (dispatchedKind[info.key] == SignalCallKind.ONGOING_CALL) return
                dispatchedKind[info.key] = SignalCallKind.ONGOING_CALL
                runtimeError = null
                dispatch(CallEvent.SignalCallActive(info.key))
            }
            SignalCallKind.OTHER -> Unit
        }
    }

    private fun onRinging(info: SignalNotificationInfo, caller: Contact?) {
        if (caller == null) {
            Log.i(TAG, "Incoming Signal call refused: unknown caller or group call")
            dispatch(CallEvent.SignalIncomingRinging(null, info.key))
            return
        }
        val current = machine
        val currentKey = (current as? CallState.Incoming)?.key ?: (current as? CallState.Connecting)?.key
        if (currentKey == info.key) {
            // Meme notification que l'appel en cours : la machine compare les appelants (meme contact :
            // simple mise a jour ; autre contact : l'appel en cours se termine, la sonnerie est refusee).
            dispatch(CallEvent.SignalIncomingRinging(caller, info.key))
            return
        }
        val decision = try {
            if (!canReturnToForeground()) {
                // Notre ecran ne reviendrait pas apres l'appel : refus avant toute sonnerie.
                Log.w(TAG, "Overlay app-op missing: incoming call refused")
                RuleDecision.Deny(DenyReason.NOT_PERMITTED)
            } else {
                rules.canReceive(caller, System.currentTimeMillis(), busy = machine.isBusy)
            }
        } catch (e: Exception) {
            Log.e(TAG, "rules.canReceive failed", e)
            RuleDecision.Deny(DenyReason.NOT_PERMITTED)
        }
        if (decision is RuleDecision.Deny) {
            Log.i(TAG, "Incoming Signal call from ${caller.id} refused: ${decision.reason}")
            dispatch(CallEvent.Denied(caller, decision.reason, CallDirection.CONTACT_TO_CHILD, info.key))
        } else {
            Log.i(TAG, "Incoming Signal call from ${caller.id}")
            dispatch(CallEvent.SignalIncomingRinging(caller, info.key))
        }
    }

    private fun forget(key: String) {
        val wasPresent = present.remove(key) != null
        intentsByKey.remove(key)
        dispatchedKind.remove(key)
        ringCallerByKey.remove(key)
        if (!wasPresent) return
        if ((machine as? CallState.Incoming)?.key == key) {
            // La sonnerie a disparu avant l'appui de l'enfant : l'appelant a raccroche. Fin immediate,
            // sans delai de grace (il ne sert qu'apres la reponse, quand Signal change de notification).
            cancelGoneCheck()
            dispatch(CallEvent.SignalCallNotificationsGone)
            return
        }
        if (present.isEmpty()) scheduleGoneCheck()
    }

    private fun resync(active: List<StatusBarNotification>) {
        val posted = active.map { SignalNotificationAdapter.toInfo(app, it) to SignalNotificationAdapter.intents(it) }
        val keys = posted.map { it.first.key }.toSet()
        (present.keys - keys).toList().forEach(::forget) // retirees pendant la deconnexion
        posted.forEach { (info, intents) -> handlePosted(info, intents) }
        if (present.isEmpty() && machine.isBusy) scheduleGoneCheck()
    }

    /** Signal swaps its notifications (ringing -> connecting -> call): wait a little before concluding. */
    private fun scheduleGoneCheck() {
        cancelGoneCheck()
        val check = Runnable {
            goneCheck = null
            if (present.isEmpty()) dispatch(CallEvent.SignalCallNotificationsGone)
        }
        goneCheck = check
        main.postDelayed(check, GONE_GRACE_MS)
    }

    private fun cancelGoneCheck() {
        goneCheck?.let { main.removeCallbacks(it) }
        goneCheck = null
    }

    /** The listener stayed disconnected during a call: end it (capture blocked, Signal told to hang up). */
    private fun scheduleListenerLostCheck() {
        cancelListenerLostCheck()
        val check = Runnable {
            listenerLostCheck = null
            guarded("listener check") {
                if (started && machine.isBusy && SignalNotificationListener.current == null) {
                    Log.w(TAG, "Signal notifications still not visible: ending the call")
                    adminLog("appel arrêté", "les notifications de Signal ne sont plus visibles")
                    dispatch(CallEvent.HangUpRequested)
                }
            }
        }
        listenerLostCheck = check
        main.postDelayed(check, LISTENER_LOST_MS)
    }

    private fun cancelListenerLostCheck() {
        listenerLostCheck?.let { main.removeCallbacks(it) }
        listenerLostCheck = null
    }

    /**
     * Signal settings that silently break our calls, seen in its call notifications: names hidden
     * (every caller refused) or background restriction (no CallStyle: nothing can ring or be declined).
     * Shown in the admin status and written once to the admin log.
     */
    private fun checkSignalConfig(info: SignalNotificationInfo) {
        val problem = when {
            SignalNotifications.namesHidden(info) -> NAMES_HIDDEN_ERROR
            SignalNotifications.looksBackgroundRestricted(info) -> BACKGROUND_RESTRICTED_ERROR
            else -> null
        }
        if (problem == null) {
            // Notification d'appel complete (CallStyle et contact) : le reglage a ete corrige.
            if (configError != null && info.hasCallStyle && info.personUri != null) {
                configError = null
                lastLoggedConfigError = null
                refreshStatus()
            }
            return
        }
        if (configError != problem) {
            configError = problem
            refreshStatus()
        }
        if (lastLoggedConfigError != problem) {
            lastLoggedConfigError = problem
            Log.w(TAG, "Signal setting breaks the calls: $problem")
            adminLog("réglage de Signal à corriger", problem)
        }
    }

    /** Why a call cannot be watched safely right now, or null. */
    private fun cannotWatchCall(): String? = when {
        SignalNotificationListener.current == null -> "notification listener not connected"
        !canReturnToForeground() -> "overlay app-op missing"
        else -> null
    }

    private fun canReturnToForeground(): Boolean = try {
        android.provider.Settings.canDrawOverlays(app)
    } catch (e: Exception) {
        false
    }

    // -----------------------------------------------------------------------
    // State machine
    // -----------------------------------------------------------------------

    private fun dispatch(event: CallEvent) {
        queue.addLast(event)
        if (dispatching) return
        dispatching = true
        try {
            while (queue.isNotEmpty()) {
                val e = queue.removeFirst()
                val old = machine
                val t = CallStateMachine.reduce(old, e, System.currentTimeMillis(), settings.settings.value)
                machine = t.state
                if (old::class != t.state::class || old.callId != t.state.callId) onPhaseChanged(t.state)
                t.actions.forEach(::execute)
                publish()
            }
        } catch (t: Throwable) {
            queue.clear()
            failClosed(t)
        } finally {
            dispatching = false
        }
    }

    private fun execute(action: CallAction) {
        try {
            when (action) {
                CallAction.AllowCapture -> mediaGuard.allowCapture()
                CallAction.BlockCapture -> mediaGuard.blockCapture()
                is CallAction.LaunchSignalVideoCall -> launchSignal(action.contact)
                is CallAction.SendAnswer -> sendAnswer(action.key)
                is CallAction.SendDecline -> sendFirst(action.key, includeOthers = false) { listOf(it.decline, it.hangUp) }
                is CallAction.SendHangUp -> sendFirst(action.key, includeOthers = true) { listOf(it.hangUp, it.decline) }
                CallAction.BringAppToFront -> ringer.bringAppToFront()
                is CallAction.Speak -> prompts.play(null, action.text)
                is CallAction.Log -> callLog.append(action.entry)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Action ${action.javaClass.simpleName} failed", e)
            if (action == CallAction.AllowCapture) safeBlockCapture()
        }
    }

    private fun publish() {
        _state.value = CallStateMachine.toUiState(machine)
    }

    private fun onPhaseChanged(state: CallState) {
        cancelTimers()
        for (spec in CallStateMachine.timersFor(state, settings.settings.value)) {
            schedule(spec.delayMs) { dispatch(spec.event) }
        }
        if (state is CallState.Incoming) {
            // L'ecran plein page de Signal peut passer devant le notre : on revient devant.
            for (delay in REFRONT_DELAYS_MS) {
                schedule(delay) { if ((machine as? CallState.Incoming)?.callId == state.callId) ringer.bringAppToFront() }
            }
        }
        if (state is CallState.Ended) {
            // Filet de securite : Signal a ignore notre raccrochage, l'appel est encore la.
            schedule(HANG_UP_RETRY_MS) {
                val stillThere = present.values.any { SignalNotifications.classify(it) == SignalCallKind.ONGOING_CALL }
                if (machine.isFree && stillThere) {
                    Log.w(TAG, "Signal call still active after the end: hanging up again")
                    safeBlockCapture()
                    execute(CallAction.SendHangUp(null))
                    ringer.bringAppToFront()
                }
            }
        }
    }

    private fun schedule(delayMs: Long, block: () -> Unit) {
        lateinit var r: Runnable
        r = Runnable {
            timers.remove(r)
            guarded("timer") { block() }
        }
        timers += r
        main.postDelayed(r, delayMs)
    }

    private fun cancelTimers() {
        timers.forEach { main.removeCallbacks(it) }
        timers.clear()
    }

    // -----------------------------------------------------------------------
    // Signal actions
    // -----------------------------------------------------------------------

    private fun launchSignal(contact: Contact) {
        val result = launcher.launch(contact.phoneNumber)
        Log.i(TAG, "Signal video call to ${contact.id}: $result")
        if (result != SignalLauncher.Result.OK) {
            runtimeError = SignalLauncher.message(result)
            refreshStatus()
            dispatch(CallEvent.SignalUnavailable(result.name))
        }
    }

    private fun sendAnswer(key: String) {
        val intents = intentsByKey[key]
        // Repli : ouvrir l'ecran d'appel entrant de Signal (l'enfant y appuie une seconde fois).
        val candidates = listOfNotNull(intents?.answer, intents?.fullScreen, intents?.content)
        if (candidates.none(::send)) {
            Log.w(TAG, "Cannot answer the Signal call")
            dispatch(CallEvent.SignalUnavailable("answer failed"))
        }
    }

    /** Sends the first PendingIntent that works for [key] (then, if allowed, for any Signal call). */
    private fun sendFirst(key: String?, includeOthers: Boolean, pick: (SignalCallIntents) -> List<PendingIntent?>) {
        val own = key?.let { intentsByKey[it] }?.let(pick).orEmpty()
        val others = if (includeOthers) intentsByKey.filterKeys { it != key }.values.flatMap(pick) else emptyList()
        if ((own + others).filterNotNull().none(::send)) Log.w(TAG, "No Signal action could be sent")
    }

    /** PendingIntent.send with background activity start allowed (we are in front after a tap). */
    private fun send(pi: PendingIntent): Boolean = try {
        val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(balMode())
        pi.send(app, 0, null, null, null, null, options.toBundle())
        true
    } catch (e: PendingIntent.CanceledException) {
        false
    } catch (e: Exception) {
        Log.w(TAG, "PendingIntent.send failed", e)
        false
    }

    @Suppress("DEPRECATION")
    private fun balMode(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED

    // -----------------------------------------------------------------------
    // Contacts and status
    // -----------------------------------------------------------------------

    private fun onContactsChanged(list: List<Contact>) {
        // Contact retire, numero change ou droit retire pendant un appel : on raccroche.
        val current = currentContact(machine)
        if (current != null && !stillAllowed(current, list)) {
            Log.i(TAG, "Contact ${current.first.id} changed during the call: hanging up")
            dispatch(CallEvent.HangUpRequested)
        }
        background.launch { syncNow(list) }
    }

    private fun currentContact(s: CallState): Pair<Contact, CallDirection>? = when (s) {
        is CallState.Outgoing -> s.contact to CallDirection.CHILD_TO_CONTACT
        is CallState.Incoming -> s.contact to CallDirection.CONTACT_TO_CHILD
        is CallState.Connecting -> s.contact to CallDirection.CONTACT_TO_CHILD
        is CallState.InCall -> s.contact to s.direction
        is CallState.Idle, is CallState.Ended -> null
    }

    private fun stillAllowed(current: Pair<Contact, CallDirection>, list: List<Contact>): Boolean {
        val (contact, direction) = current
        val stored = list.firstOrNull { it.id == contact.id } ?: return false
        if (stored.phoneNumber != contact.phoneNumber) return false
        return if (direction == CallDirection.CHILD_TO_CONTACT) stored.childCanCall else stored.canCallChild
    }

    private suspend fun syncNow(list: List<Contact>) {
        syncMutex.withLock {
            try {
                val r = contactsSync.sync(list)
                if (r.inserted + r.updated + r.deleted > 0) {
                    Log.i(TAG, "Address book synced: +${r.inserted} ~${r.updated} -${r.deleted}")
                }
                if (runtimeError == CONTACTS_ERROR) runtimeError = null
            } catch (e: SecurityException) {
                Log.e(TAG, "Contacts permission missing: address book not synced")
                runtimeError = CONTACTS_ERROR
            } catch (e: Exception) {
                Log.e(TAG, "Address book sync failed", e)
                runtimeError = CONTACTS_ERROR
            }
        }
        refreshStatus()
    }

    private val statusTick = object : Runnable {
        override fun run() {
            if (!started) return
            refreshStatus()
            main.postDelayed(this, STATUS_REFRESH_MS)
        }
    }

    // -----------------------------------------------------------------------
    // Watchdog: Signal in front outside a call
    // -----------------------------------------------------------------------

    private val watchdogTick = object : Runnable {
        override fun run() {
            if (!started) return
            guarded("watchdog") { checkForeground() }
            main.postDelayed(this, WATCHDOG_PERIOD_MS)
        }
    }

    /**
     * With usage access (appops GET_USAGE_STATS) and in lock task mode only (not in maintenance or
     * Signal setup), Signal may stay in front for 2 s at most:
     * - outside a call (any Signal screen): our screen comes back;
     * - during a call, on any Signal screen other than its call screen (conversation, chat list,
     *   settings: the child pressed Back or a button): Signal's call screen is reopened through its
     *   call notification, then, if that does not work, our call screen (with its red button) comes back.
     */
    private fun checkForeground() {
        if (!lockTaskActive() || !hasUsageAccess()) {
            signalInFrontSinceMs = 0L
            lastUsageQueryMs = 0L
            escapeAttempts = 0
            return
        }
        val pkg = currentForegroundPackage()
        val duringCall = machine.signalMayBeInFront
        val escaped = pkg == SIGNAL_PACKAGE &&
            (!duringCall || !SignalNotifications.isCallScreenActivity(foregroundClass))
        if (!escaped) {
            signalInFrontSinceMs = 0L
            escapeAttempts = 0
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (signalInFrontSinceMs == 0L) {
            signalInFrontSinceMs = now
            return
        }
        if (now - signalInFrontSinceMs < SIGNAL_FRONT_LIMIT_MS) return
        signalInFrontSinceMs = now
        if (duringCall) {
            Log.w(TAG, "Signal left its call screen during a call: back to the call")
            returnToCallScreen()
            if (lastEscapeLoggedCallId != machine.callId) {
                lastEscapeLoggedCallId = machine.callId
                adminLog("Signal hors de son écran d'appel pendant un appel", "retour à l'écran d'appel")
            }
            return
        }
        Log.w(TAG, "Signal in front outside a call: bringing the app back")
        ringer.bringAppToFront()
        if (lastWatchdogAdminLogMs == 0L || now - lastWatchdogAdminLogMs > WATCHDOG_ADMIN_LOG_MS) {
            lastWatchdogAdminLogMs = now
            adminLog("Signal au premier plan hors appel", "retour à l'écran de l'enfant")
        }
    }

    /** First try: Signal's call screen (content intent of its call notification). Then our screen. */
    private fun returnToCallScreen() {
        val first = escapeAttempts++ == 0
        val callScreen = if (first) callScreenIntent() else null
        if (callScreen != null && send(callScreen)) return
        ringer.bringAppToFront()
    }

    private fun callScreenIntent(): PendingIntent? {
        val keys = listOfNotNull((machine as? CallState.InCall)?.key) + present.keys
        return keys.firstNotNullOfOrNull { key -> intentsByKey[key]?.content }
    }

    private fun currentForegroundPackage(): String? {
        val usm = app.getSystemService(UsageStatsManager::class.java) ?: return foregroundPackage
        val end = System.currentTimeMillis()
        val begin = if (lastUsageQueryMs == 0L || lastUsageQueryMs > end) end - USAGE_LOOKBACK_MS else lastUsageQueryMs
        val events = usm.queryEvents(begin, end) ?: return foregroundPackage
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                foregroundPackage = event.packageName
                foregroundClass = event.className
            }
        }
        lastUsageQueryMs = end
        return foregroundPackage
    }

    private fun adminLog(action: String, details: String) {
        try {
            adminLog.append(ACTOR, action, details)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot write the admin log", e)
        }
    }

    @Suppress("DEPRECATION") // remplacant non disponible avant Android 16 (minSdk 34)
    private fun hasUsageAccess(): Boolean = try {
        val ops = app.getSystemService(AppOpsManager::class.java)
        ops?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName) ==
            AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) {
        false
    }

    private fun lockTaskActive(): Boolean = try {
        app.getSystemService(ActivityManager::class.java)?.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    } catch (e: Exception) {
        false
    }

    // -----------------------------------------------------------------------
    // Fail closed
    // -----------------------------------------------------------------------

    /** Unexpected error: capture blocked, any Signal call hung up, our screen back. Never crashes. */
    private fun failClosed(t: Throwable) {
        Log.e(TAG, "Call engine error, failing closed", t)
        safeBlockCapture()
        val current = currentContact(machine)
        if (current != null) {
            intentsByKey.values.forEach { intents -> listOfNotNull(intents.hangUp, intents.decline).firstOrNull(::send) }
            machine = CallState.Ended(machine.callId, current.first, CallOutcome.SIGNAL_UNAVAILABLE)
            try {
                callLog.append(
                    CallLogEntry(System.currentTimeMillis(), current.first.id, current.second, CallOutcome.SIGNAL_UNAVAILABLE),
                )
                onPhaseChanged(machine)
            } catch (e: Exception) {
                Log.e(TAG, "Cannot finish the call cleanly", e)
            }
            ringer.bringAppToFront()
        }
        publish()
    }

    private fun safeBlockCapture() {
        try {
            mediaGuard.blockCapture()
        } catch (e: Exception) {
            Log.e(TAG, "blockCapture failed", e)
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            guarded("main") { block() }
        } else {
            main.post { guarded("main") { block() } }
        }
    }

    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "Error in $what", t)
            failClosed(t)
        }
    }

    private companion object {
        const val TAG = "Tablette/SignalCall"
        const val ACTOR = "système"
        const val CONTACTS_ERROR = "Carnet d'adresses non synchronisé : Signal ne trouve pas les contacts"
        const val NAMES_HIDDEN_ERROR =
            "Signal cache le nom des appelants : tous les appels sont refusés. Dans Signal : Réglages > " +
                "Notifications > Afficher : « Nom seulement » (ou « Nom et message »)"
        const val BACKGROUND_RESTRICTED_ERROR =
            "Signal est restreint en arrière-plan : les appels ne peuvent pas sonner sur notre écran. " +
                "Réglages > Applications > Signal > Batterie : « Non restreinte »"
        const val GONE_GRACE_MS = 2_000L
        const val LISTENER_LOST_MS = 30_000L
        const val HANG_UP_RETRY_MS = 2_500L
        const val WATCHDOG_PERIOD_MS = 1_000L
        const val SIGNAL_FRONT_LIMIT_MS = 2_000L
        const val USAGE_LOOKBACK_MS = 10_000L
        const val WATCHDOG_ADMIN_LOG_MS = 10 * 60_000L
        const val STATUS_REFRESH_MS = 30 * 60_000L
        val REFRONT_DELAYS_MS = listOf(700L, 2_000L)
    }
}
