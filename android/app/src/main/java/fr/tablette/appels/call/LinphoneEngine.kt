package fr.tablette.appels.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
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
import fr.tablette.appels.core.RegistrationState
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.RulesEngine
import fr.tablette.appels.core.SettingsRepository
import fr.tablette.appels.core.SipAccountRepository
import fr.tablette.appels.core.SipAddresses
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.linphone.core.Account
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.LogCollectionState
import org.linphone.core.LogLevel
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason
import org.linphone.core.TransportType
import java.io.File
import org.linphone.core.RegistrationState as LinphoneRegistrationState

/**
 * Call engine built on linphone-sdk (architecture 4.3, securite 3.3 to 3.6).
 *
 * Rules enforced here:
 * - nothing is ever answered or placed without answer()/placeCall(), which the UI calls only
 *   from the child's tap on the big green button;
 * - unknown or denied callers are declined with 480 before any ringing;
 * - after the tap, camera, microphone, speaker and remote video stay closed until the
 *   ZRTP gate (ZrtpGate) opens for THIS call; any later drop closes everything and hangs up;
 * - every end of call blocks capture again (MediaGuard) and writes a CallLogEntry (no IP).
 *
 * Threading: every Linphone call happens on the main thread (core auto-iterate).
 * Public methods may be called from any thread; they are posted to the main thread.
 */
class LinphoneEngine(
    private val context: Context,
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
    private val rules: RulesEngine,
    private val sipAccount: SipAccountRepository,
    private val callLog: CallLogRepository,
    private val mediaGuard: MediaGuard,
    private val prompts: PromptPlayer,
    private val ringer: Ringer,
) : CallEngine {

    private val main = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<CallUiState>(CallUiState.Idle)
    override val state: StateFlow<CallUiState> = _state.asStateFlow()

    private val _registration = MutableStateFlow(RegistrationState.NONE)
    override val registration: StateFlow<RegistrationState> = _registration.asStateFlow()

    /** Hardening violations found at the last start (empty = OK). For the admin integrity screen. */
    @Volatile
    var hardeningViolations: List<String> = emptyList()
        private set

    /** Non-fatal hardening notes, for example the TLS DONTBIND fallback. */
    @Volatile
    var hardeningNotes: List<String> = emptyList()
        private set

    private var core: Core? = null
    private var coreStarted = false
    private var accountConfigured = false
    private var current: Session? = null

    /** True only while inviteAddressWithParams() runs: the outgoing call being created is ours. */
    private var creatingOwnCall = false

    private var remoteView: TextureView? = null
    private var previewView: TextureView? = null

    /** Everything we know about ONE call. A new call always starts from a fresh Session. */
    private class Session(
        val call: Call,
        val contact: Contact,
        val direction: CallDirection,
        val isVerification: Boolean,
    ) {
        val startedAtEpochMs = System.currentTimeMillis()

        /** Jeton "l'enfant a appuye" : answer() pour un appel entrant, placeCall() pour un sortant. */
        var childTapped = false

        /** Media session accepted: answer() done (incoming) or remote answered (outgoing). */
        var answered = false
        var gateStartElapsed = 0L
        var connectedAtElapsed = 0L
        var connectedAtEpochMs = 0L

        /** Last value reported by onCallEncryptionChanged for THIS call. */
        var encryptionOn = false
        var gateOpen = false
        var outcome: CallOutcome? = null
        var ended = false
        var ringTimeout: Runnable? = null
        val timers = mutableListOf<Runnable>()
    }

    // -----------------------------------------------------------------------
    // Linphone callbacks (main thread)
    // -----------------------------------------------------------------------

    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(
            core: Core,
            account: Account,
            state: LinphoneRegistrationState?,
            message: String,
        ) {
            Log.i(TAG, "Registration state: $state")
            _registration.value = mapRegistration(state)
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State?, message: String) {
            guarded("onCallStateChanged") { onCallState(core, call, state) }
        }

        override fun onCallEncryptionChanged(core: Core, call: Call, on: Boolean, authenticationToken: String?) {
            guarded("onCallEncryptionChanged") {
                val s = current
                if (s != null && sameCall(s.call, call)) {
                    Log.i(TAG, "Encryption changed: on=$on")
                    s.encryptionOn = on
                    evaluateGate(s)
                }
            }
        }

        override fun onTransferStateChanged(core: Core, transfered: Call, callState: Call.State?) {
            // auto_accept_refer=0 : aucun transfert n'est suivi.
            Log.w(TAG, "Transfer state changed ($callState): ignored")
        }

        override fun onNetworkReachable(core: Core, reachable: Boolean) {
            Log.i(TAG, "Network reachable: $reachable")
            if (reachable && accountConfigured) guarded("refreshRegisters") { core.refreshRegisters() }
        }
    }

    // -----------------------------------------------------------------------
    // CallEngine
    // -----------------------------------------------------------------------

    override fun start() {
        onMain {
            try {
                startInternal()
            } catch (t: Throwable) {
                // Pas de crash (bibliotheque native absente, emulateur...) : on journalise et on reste hors ligne.
                Log.e(TAG, "Cannot start the call engine", t)
                mediaGuard.blockCapture()
                _registration.value = RegistrationState.FAILED
            }
        }
    }

    override fun stop() {
        onMain {
            current?.let { s ->
                s.outcome = s.outcome ?: CallOutcome.CANCELLED
                closeCapture(s)
                safeTerminate(s.call)
                finish(s, null)
            }
            mediaGuard.blockCapture()
            ringer.stop()
            core?.let { c ->
                c.removeListener(listener)
                try {
                    c.stop()
                } catch (t: Throwable) {
                    Log.w(TAG, "core.stop() failed", t)
                }
            }
            core = null
            coreStarted = false
            accountConfigured = false
            _registration.value = RegistrationState.NONE
        }
    }

    override fun placeCall(contact: Contact) {
        onMain { placeOutgoing(contact, verification = false) }
    }

    override fun placeVerificationCall(contact: Contact) {
        onMain { placeOutgoing(contact, verification = true) }
    }

    override fun answer() {
        onMain {
            val s = current
            val c = core
            if (s == null || c == null || s.direction != CallDirection.CONTACT_TO_CHILD || s.answered ||
                _state.value !is CallUiState.Incoming
            ) {
                Log.w(TAG, "answer() ignored: no ringing incoming call")
                return@onMain
            }
            val call = s.call
            val callState = call.getState()
            if (callState != Call.State.IncomingReceived && callState != Call.State.IncomingEarlyMedia) {
                Log.w(TAG, "answer() ignored: call state is $callState")
                return@onMain
            }
            ringer.stop()
            s.ringTimeout?.let { main.removeCallbacks(it) }
            s.childTapped = true

            // Avant le decroche : tout reste ferme (verrous systeme, micro, haut-parleur, camera).
            mediaGuard.blockCapture()
            muteCall(call)
            selectFrontCamera(c)
            val params = c.createCallParams(call)
            if (params == null) {
                Log.e(TAG, "createCallParams failed")
                s.outcome = CallOutcome.NETWORK_ERROR
                terminate(s)
                return@onMain
            }
            params.setMediaEncryption(MediaEncryption.ZRTP)
            params.setVideoEnabled(true)
            params.setMicEnabled(false)
            params.setCameraEnabled(false)

            // Etat "verification" pose avant acceptWithParams(), qui peut rappeler les listeners.
            s.answered = true
            s.gateStartElapsed = SystemClock.elapsedRealtime()
            _state.value = CallUiState.Verifying(s.contact, s.direction)

            if (call.acceptWithParams(params) != 0) {
                Log.e(TAG, "acceptWithParams failed")
                s.outcome = CallOutcome.NETWORK_ERROR
                terminate(s)
                return@onMain
            }
            if (s.ended) return@onMain
            muteCall(call) // reaffirme apres l'acceptation
            startTicker(s)
            evaluateGate(s)
        }
    }

    override fun decline() {
        onMain { current?.let { hangUpInternal(it) } }
    }

    override fun hangUp() {
        onMain { current?.let { hangUpInternal(it) } }
    }

    override fun setVideoViews(remote: TextureView?, preview: TextureView?) {
        onMain {
            remoteView = remote
            previewView = preview
            refreshVideoViews()
        }
    }

    override fun currentAuthToken(): String? {
        val s = current ?: return null
        if (s.ended) return null
        return try {
            s.call.getAuthenticationToken()
        } catch (t: Throwable) {
            null
        }
    }

    override fun markCurrentCallVerified(verified: Boolean) {
        onMain {
            val s = current ?: return@onMain
            if (!s.isVerification) {
                // La verification se fait seulement en personne, jamais pendant un appel normal.
                Log.w(TAG, "markCurrentCallVerified ignored: not a verification call")
                return@onMain
            }
            val call = s.call
            val zrtpReady = s.encryptionOn &&
                call.getCurrentParams().getMediaEncryption() == MediaEncryption.ZRTP &&
                call.getAuthenticationToken() != null
            if (verified && !zrtpReady) {
                Log.w(TAG, "markCurrentCallVerified(true) ignored: ZRTP not established")
                return@onMain
            }
            if (zrtpReady) call.setAuthenticationTokenVerified(verified)
            contacts.findById(s.contact.id)?.let { contacts.upsert(it.copy(zrtpVerifiedOnce = verified)) }
            Log.i(TAG, "Contact ${s.contact.id} marked verified=$verified")
            s.outcome = CallOutcome.COMPLETED
            closeCapture(s)
            terminate(s)
        }
    }

    // -----------------------------------------------------------------------
    // Start-up
    // -----------------------------------------------------------------------

    private fun startInternal() {
        val existing = core
        if (existing != null) {
            // Deja demarre. Si le compte a ete saisi depuis (mode administrateur), on le configure.
            if (coreStarted && !accountConfigured) configureAccount(existing)
            return
        }
        val factory = Factory.instance()
        // Les journaux de Linphone contiennent des adresses IP (SDP, ICE) : coupes.
        factory.enableLogcatLogs(false)
        factory.getLoggingService()?.setLogLevel(LogLevel.Fatal)
        factory.enableLogCollection(LogCollectionState.Disabled)

        val c = factory.createCore(File(context.filesDir, CONFIG_FILE).absolutePath, null, context)
        core = c
        mediaGuard.blockCapture()
        c.setAutoIterateEnabled(true)
        // Cache ZRTP persistant : il garde la trace des appareils verifies en personne.
        c.setZrtpSecretsFile(File(context.filesDir, ZRTP_CACHE_FILE).absolutePath)
        // Le compte vient seulement de SipAccountRepository, jamais d'un ancien linphonerc.
        removeStoredAccounts(c)

        hardeningNotes = LinphoneHardening.apply(c, factory)
        hardeningNotes.forEach { Log.w(TAG, "Hardening note: $it") }
        if (!checkHardening(c)) return

        c.addListener(listener)
        if (c.start() != 0) {
            Log.e(TAG, "core.start() failed")
            _registration.value = RegistrationState.FAILED
            return
        }
        coreStarted = true
        // Seconde verification : start() relit la configuration.
        if (!checkHardening(c)) {
            c.removeListener(listener)
            c.stop()
            coreStarted = false
            return
        }
        selectFrontCamera(c)
        configureAccount(c)
        clearLinphoneHistory()
    }

    private fun checkHardening(c: Core): Boolean {
        val violations = LinphoneHardening.verify(c)
        hardeningViolations = violations
        if (violations.isEmpty()) return true
        violations.forEach { Log.e(TAG, "Hardening violation: $it") }
        _registration.value = RegistrationState.FAILED
        return false
    }

    private fun removeStoredAccounts(c: Core) {
        val config = c.getConfig()
        for (section in config.getSectionsNamesList()) {
            if (section.startsWith("proxy_") || section.startsWith("auth_info_")) config.cleanSection(section)
        }
    }

    private fun configureAccount(c: Core) {
        val cfg = try {
            sipAccount.load()
        } catch (t: Throwable) {
            Log.e(TAG, "Cannot load the SIP account", t)
            null
        }
        if (cfg == null) {
            Log.i(TAG, "No SIP account configured yet")
            _registration.value = RegistrationState.NONE
            return
        }
        if (!SIP_USER.matches(cfg.username) || !SIP_DOMAIN.matches(cfg.domain) || cfg.password.isEmpty()) {
            Log.e(TAG, "Invalid SIP account settings")
            _registration.value = RegistrationState.FAILED
            return
        }
        val factory = Factory.instance()
        val identity = factory.createAddress("sip:${cfg.username}@${cfg.domain}")
        val server = factory.createAddress("sip:${cfg.domain};transport=tls")
        if (identity == null || server == null) {
            Log.e(TAG, "Cannot build the SIP account addresses")
            _registration.value = RegistrationState.FAILED
            return
        }

        c.clearAccounts()
        c.clearAllAuthInfo()
        val params = c.createAccountParams()
        params.setIdentityAddress(identity)
        params.setServerAddress(server)
        params.setTransport(TransportType.Tls)
        params.setOutboundProxyEnabled(true)
        params.setRegisterEnabled(true)
        params.setPublishEnabled(false)
        params.setPushNotificationAllowed(false)
        params.setRemotePushNotificationAllowed(false)
        params.setQualityReportingEnabled(false)
        c.addAuthInfo(factory.createAuthInfo(cfg.username, null, cfg.password, null, null, cfg.domain))
        val account = c.createAccount(params)
        if (c.addAccount(account) != 0) {
            Log.e(TAG, "addAccount failed")
            _registration.value = RegistrationState.FAILED
            return
        }
        c.setDefaultAccount(account)
        accountConfigured = true
        _registration.value = RegistrationState.IN_PROGRESS
    }

    // -----------------------------------------------------------------------
    // Call state machine
    // -----------------------------------------------------------------------

    private fun onCallState(core: Core, call: Call, state: Call.State?) {
        val s = current
        if (s == null || !sameCall(s.call, call)) {
            onOtherCallState(core, call, state)
            return
        }
        Log.i(TAG, "Call state: $state")
        when (state) {
            Call.State.Connected, Call.State.StreamsRunning -> onConnected(s)
            Call.State.End, Call.State.Error, Call.State.Released -> {
                finish(s, state)
                return
            }
            Call.State.UpdatedByRemote -> onUpdatedByRemote(s)
            Call.State.Referred -> Log.w(TAG, "REFER received on the current call: ignored")
            else -> Unit
        }
        // Reevaluation a chaque changement d'etat (mise a jour, reprise, pause...).
        evaluateGate(s)
    }

    /** A call that is not the current session: a new incoming call, or something to cut. */
    private fun onOtherCallState(core: Core, call: Call, state: Call.State?) {
        when (state) {
            Call.State.IncomingReceived -> onIncoming(core, call)
            Call.State.PushIncomingReceived, Call.State.Idle,
            Call.State.End, Call.State.Error, Call.State.Released, null -> Unit
            else -> {
                // L'appel sortant que placeOutgoing() est en train de creer.
                if (creatingOwnCall && call.getDir() == Call.Dir.Outgoing) return
                // Tout autre appel (transfert, remplacement, appel cree hors de ce moteur) est coupe.
                Log.w(TAG, "Unexpected call (state $state, dir ${call.getDir()}): terminating")
                safeTerminate(call)
            }
        }
    }

    private fun onIncoming(core: Core, call: Call) {
        val now = System.currentTimeMillis()
        val address = SipAddresses.normalize(call.getRemoteAddress().asStringUriOnly())
        if (call.askedToAutoanswer()) Log.w(TAG, "Incoming call asks for auto-answer: ignored")

        // Appel issu d'un transfert, ou qui veut en remplacer un autre : refuse.
        if (call.getReplaces() != null || call.getReplacedCall() != null ||
            call.getReferredByAddress() != null || call.getTransfererCall() != null
        ) {
            refuseIncoming(call, address, null, Reason.TemporarilyUnavailable, CallOutcome.DENIED_BY_RULES, "transfer or replaces")
            return
        }
        if (address == null) {
            refuseIncoming(call, null, null, Reason.TemporarilyUnavailable, CallOutcome.DENIED_BY_RULES, "invalid address")
            return
        }

        val busy = current != null || core.getCallsNb() > 1
        val (decision, contact) = try {
            rules.canReceive(address, now, busy)
        } catch (t: Throwable) {
            Log.e(TAG, "rules.canReceive failed", t)
            Pair<RuleDecision, Contact?>(RuleDecision.Deny(DenyReason.NOT_WHITELISTED), null)
        }
        if (decision !is RuleDecision.Allow || contact == null) {
            val isBusy = contact != null && decision is RuleDecision.Deny && decision.reason == DenyReason.BUSY
            if (isBusy) {
                refuseIncoming(call, address, contact, Reason.Busy, CallOutcome.BUSY, "busy")
            } else {
                // Meme code qu'une tablette eteinte (480), avant toute sonnerie.
                refuseIncoming(call, address, contact, Reason.TemporarilyUnavailable, CallOutcome.DENIED_BY_RULES, "denied")
            }
            return
        }
        if (busy) {
            refuseIncoming(call, address, contact, Reason.Busy, CallOutcome.BUSY, "busy")
            return
        }

        // Appel autorise : la tablette sonne. Rien n'est decroche ici.
        mediaGuard.blockCapture()
        val s = Session(call, contact, CallDirection.CONTACT_TO_CHILD, isVerification = false)
        current = s
        muteCall(call)
        _state.value = CallUiState.Incoming(contact)
        try {
            call.notifyRinging()
        } catch (t: Throwable) {
            Log.w(TAG, "notifyRinging failed", t)
        }
        ringer.startIncoming(contact)
        s.ringTimeout = schedule(s, ringTimeoutMs()) {
            if (!s.answered) {
                Log.i(TAG, "Incoming call not answered in time")
                s.outcome = CallOutcome.NO_ANSWER
                ringer.stop()
                declineCall(s, Reason.NotAnswered)
            }
        }
    }

    private fun refuseIncoming(
        call: Call,
        address: String?,
        contact: Contact?,
        reason: Reason,
        outcome: CallOutcome,
        why: String,
    ) {
        Log.i(TAG, "Incoming call refused ($why), contact=${contact?.id ?: "unknown"}")
        val rc = try {
            call.decline(reason)
        } catch (t: Throwable) {
            Log.w(TAG, "decline failed", t)
            -1
        }
        if (rc != 0) safeTerminate(call)
        appendLog(System.currentTimeMillis(), contact, address ?: INVALID_ADDRESS, CallDirection.CONTACT_TO_CHILD, outcome, 0)
    }

    private fun placeOutgoing(contact: Contact, verification: Boolean) {
        if (current != null) {
            Log.w(TAG, "Outgoing call ignored: a call is already active")
            return
        }
        val now = System.currentTimeMillis()
        if (!verification) {
            val decision = try {
                rules.canChildCall(contact, now)
            } catch (t: Throwable) {
                Log.e(TAG, "rules.canChildCall failed", t)
                RuleDecision.Deny(DenyReason.NOT_PERMITTED)
            }
            if (decision is RuleDecision.Deny) {
                Log.i(TAG, "Outgoing call to ${contact.id} denied: ${decision.reason}")
                appendLog(now, contact, contact.sipAddress, CallDirection.CHILD_TO_CONTACT, CallOutcome.DENIED_BY_RULES, 0)
                publishEnded(contact, CallOutcome.DENIED_BY_RULES)
                speak(denyText(decision.reason, contact.displayName))
                return
            }
        }

        val c = core
        if (c == null || !coreStarted) {
            Log.e(TAG, "Cannot place call: engine not started")
            failBeforeCall(now, contact, verification)
            return
        }
        val target = SipAddresses.normalize(contact.sipAddress)
        val address = target?.let { Factory.instance().createAddress(it) }
        val params = c.createCallParams(null)
        if (address == null || params == null) {
            Log.e(TAG, "Cannot place call to ${contact.id}: invalid address or parameters")
            failBeforeCall(now, contact, verification)
            return
        }
        if (!verification) rules.recordAttempt(contact.id, now)

        // ZRTP + video negociee, mais micro et camera fermes jusqu'a la porte ZRTP.
        params.setMediaEncryption(MediaEncryption.ZRTP)
        params.setVideoEnabled(true)
        params.setMicEnabled(false)
        params.setCameraEnabled(false)
        params.setEarlyMediaSendingEnabled(false)

        mediaGuard.blockCapture()
        selectFrontCamera(c)
        creatingOwnCall = true
        val call = try {
            c.inviteAddressWithParams(address, params)
        } catch (t: Throwable) {
            Log.e(TAG, "inviteAddressWithParams failed", t)
            null
        } finally {
            creatingOwnCall = false
        }
        if (call == null) {
            failBeforeCall(now, contact, verification)
            return
        }

        val s = Session(call, contact, CallDirection.CHILD_TO_CONTACT, verification)
        s.childTapped = true
        current = s
        muteCall(call)
        _state.value = CallUiState.Outgoing(contact)
        s.ringTimeout = schedule(s, ringTimeoutMs()) {
            if (s.connectedAtElapsed == 0L) {
                Log.i(TAG, "Outgoing call not answered in time")
                s.outcome = CallOutcome.NO_ANSWER
                terminate(s)
            }
        }
        // L'appel a pu echouer pendant inviteAddressWithParams().
        val callState = call.getState()
        if (callState in END_STATES) finish(s, callState)
    }

    private fun failBeforeCall(atEpochMs: Long, contact: Contact, verification: Boolean) {
        appendLog(atEpochMs, contact, contact.sipAddress, CallDirection.CHILD_TO_CONTACT, CallOutcome.NETWORK_ERROR, 0)
        publishEnded(contact, CallOutcome.NETWORK_ERROR)
        if (!verification) speak(failedText(contact.displayName))
    }

    private fun onConnected(s: Session) {
        if (s.connectedAtElapsed == 0L) {
            s.connectedAtElapsed = SystemClock.elapsedRealtime()
            s.connectedAtEpochMs = System.currentTimeMillis()
            s.ringTimeout?.let { main.removeCallbacks(it) }
            scheduleDurationLimits(s)
        }
        when (s.direction) {
            CallDirection.CONTACT_TO_CHILD -> if (!s.childTapped) {
                // Ne doit jamais arriver : un appel entrant connecte sans l'appui de l'enfant.
                Log.e(TAG, "Incoming call connected without the child's tap: terminating")
                s.outcome = CallOutcome.NOT_VERIFIED
                closeCapture(s)
                terminate(s)
            }
            CallDirection.CHILD_TO_CONTACT -> if (!s.answered) {
                s.answered = true
                s.gateStartElapsed = SystemClock.elapsedRealtime()
                _state.value = CallUiState.Verifying(s.contact, s.direction)
                startTicker(s)
            }
        }
    }

    private fun scheduleDurationLimits(s: Session) {
        val maxMs = settings.settings.value.maxCallMinutes.coerceAtLeast(1) * 60_000L
        val warnAtMs = if (maxMs > 60_000L) maxMs - 60_000L else maxMs / 2
        schedule(s, warnAtMs) {
            if (!s.isVerification) speak(GOODBYE_SOON_TEXT)
        }
        schedule(s, maxMs) {
            Log.i(TAG, "Maximum call duration reached")
            s.outcome = s.outcome ?: CallOutcome.COMPLETED
            closeCapture(s)
            terminate(s)
        }
    }

    // -----------------------------------------------------------------------
    // ZRTP gate
    // -----------------------------------------------------------------------

    private fun evaluateGate(s: Session) {
        if (s.ended || !s.answered || !s.childTapped || current !== s) return
        val call = s.call
        val input = GateInput(
            isZrtp = s.encryptionOn && call.getCurrentParams().getMediaEncryption() == MediaEncryption.ZRTP,
            sasVerified = call.getAuthenticationTokenVerified(),
            cacheMismatch = call.getZrtpCacheMismatchFlag(),
            elapsedMs = SystemClock.elapsedRealtime() - s.gateStartElapsed,
            timeoutMs = gateTimeoutMs(),
            isVerificationCall = s.isVerification,
        )
        val decision = ZrtpGate.decide(input)
        when {
            decision == GateDecision.OPEN -> if (!s.gateOpen) openCapture(s)
            s.gateOpen -> onGateDropped(s, input)
            decision == GateDecision.REJECT -> rejectCall(s, input)
            else -> Unit // WAIT
        }
    }

    /** The gate was open and is not any more: cut everything at once (securite 3.4, T7). */
    private fun onGateDropped(s: Session, input: GateInput) {
        closeCapture(s)
        if (!REGATE_INSTEAD_OF_HANGUP || input.cacheMismatch) {
            rejectCall(s, input)
            return
        }
        // Mode optionnel : capture deja coupee, nouvelle verification dans le delai de la porte.
        Log.w(TAG, "ZRTP gate dropped: capture closed, verifying again")
        s.gateStartElapsed = SystemClock.elapsedRealtime()
        _state.value = CallUiState.Verifying(s.contact, s.direction)
    }

    private fun rejectCall(s: Session, input: GateInput) {
        Log.w(
            TAG,
            "ZRTP gate closed the call (zrtp=${input.isZrtp}, verified=${input.sasVerified}, " +
                "mismatch=${input.cacheMismatch})",
        )
        s.outcome = CallOutcome.NOT_VERIFIED
        closeCapture(s)
        terminate(s)
    }

    /**
     * The remote asks to change the session (typically: a locked iPhone answered audio-only and
     * adds video once unlocked). By default Linphone applies the video policy (automatically_accept=0):
     * video is NOT added and the call goes on in audio. Only in REGATE_INSTEAD_OF_HANGUP mode, and only
     * while the gate is open, do we accept the video stream; the new stream is then verified again.
     */
    private fun onUpdatedByRemote(s: Session) {
        if (!REGATE_INSTEAD_OF_HANGUP || !s.gateOpen) return
        val c = core ?: return
        val call = s.call
        val remoteWantsVideo = call.getRemoteParams()?.isVideoEnabled() == true
        if (!remoteWantsVideo || call.getCurrentParams().isVideoEnabled()) return
        val params = c.createCallParams(call) ?: return
        params.setMediaEncryption(MediaEncryption.ZRTP)
        params.setVideoEnabled(true)
        if (call.deferUpdate() != 0) return
        if (call.acceptUpdate(params) != 0) call.acceptUpdate(null)
    }

    private fun startTicker(s: Session) {
        val tick = object : Runnable {
            override fun run() {
                if (s.ended) return
                guarded("gate ticker") { evaluateGate(s) }
                if (!s.ended) main.postDelayed(this, GATE_TICK_MS)
            }
        }
        s.timers += tick
        main.postDelayed(tick, GATE_TICK_MS)
    }

    private fun openCapture(s: Session) {
        if (s.ended || s.isVerification || !s.childTapped) return
        Log.i(TAG, "ZRTP gate open: capture allowed")
        mediaGuard.allowCapture()
        val call = s.call
        call.setMicrophoneMuted(false)
        call.setSpeakerMuted(false)
        call.setCameraEnabled(true)
        s.gateOpen = true
        refreshVideoViews()
        val since = if (s.connectedAtEpochMs > 0L) s.connectedAtEpochMs else System.currentTimeMillis()
        _state.value = CallUiState.InCall(s.contact, since)
    }

    /** Closes everything for this call: system locks first, then Linphone mute, then video windows. */
    private fun closeCapture(s: Session) {
        s.gateOpen = false
        try {
            mediaGuard.blockCapture()
        } catch (t: Throwable) {
            Log.e(TAG, "blockCapture failed", t)
        }
        muteCall(s.call)
        refreshVideoViews()
    }

    private fun muteCall(call: Call) {
        try {
            call.setMicrophoneMuted(true)
            call.setSpeakerMuted(true)
            call.setCameraEnabled(false)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot mute the call", t)
        }
    }

    /** Remote video and self view are attached only while the gate is open for the current call. */
    private fun refreshVideoViews() {
        val c = core ?: return
        val open = current?.gateOpen == true
        try {
            c.setNativeVideoWindowId(if (open) remoteView else null)
            c.setNativePreviewWindowId(if (open) previewView else null)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot update video windows", t)
        }
    }

    private fun selectFrontCamera(c: Core) {
        try {
            val cameras = c.getVideoDevicesList().filterNot { it.contains("StaticImage", ignoreCase = true) }
            val front = cameras.firstOrNull { it.contains("front", ignoreCase = true) } ?: cameras.lastOrNull() ?: return
            if (c.getVideoDevice() != front) c.setVideoDevice(front)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot select the front camera", t)
        }
    }

    // -----------------------------------------------------------------------
    // End of call
    // -----------------------------------------------------------------------

    private fun hangUpInternal(s: Session) {
        if (s.direction == CallDirection.CONTACT_TO_CHILD && !s.answered) {
            s.outcome = CallOutcome.DECLINED
            ringer.stop()
            declineCall(s, Reason.Declined)
            return
        }
        s.outcome = s.outcome ?: if (s.connectedAtElapsed > 0L) CallOutcome.COMPLETED else CallOutcome.CANCELLED
        closeCapture(s)
        terminate(s)
    }

    private fun declineCall(s: Session, reason: Reason) {
        val rc = try {
            s.call.decline(reason)
        } catch (t: Throwable) {
            Log.w(TAG, "decline failed", t)
            -1
        }
        if (rc != 0) terminate(s)
    }

    private fun terminate(s: Session) {
        if (s.ended) return
        val rc = try {
            s.call.terminate()
        } catch (t: Throwable) {
            Log.w(TAG, "terminate failed", t)
            -1
        }
        if (rc != 0) {
            finish(s, null)
            return
        }
        // Filet de securite si la fin d'appel n'arrive jamais.
        main.postDelayed({ if (!s.ended) finish(s, null) }, FORCE_FINISH_MS)
    }

    private fun safeTerminate(call: Call) {
        try {
            call.terminate()
        } catch (t: Throwable) {
            Log.w(TAG, "terminate failed", t)
        }
    }

    /** Runs exactly once per session, whatever ended the call. */
    private fun finish(s: Session, state: Call.State?) {
        if (s.ended) return
        s.ended = true
        s.timers.forEach { main.removeCallbacks(it) }
        s.timers.clear()
        closeCapture(s)
        ringer.stop()

        val outcome = outcomeFor(s, state)
        val durationSeconds =
            if (s.connectedAtElapsed > 0L) (SystemClock.elapsedRealtime() - s.connectedAtElapsed) / 1000 else 0L
        Log.i(TAG, "Call ended: contact=${s.contact.id}, outcome=$outcome, ${durationSeconds}s")
        appendLog(s.startedAtEpochMs, s.contact, s.contact.sipAddress, s.direction, outcome, durationSeconds)

        if (current === s) current = null
        // Ne pas garder l'ecran d'appel en memoire apres la fin.
        remoteView = null
        previewView = null
        refreshVideoViews()
        publishEnded(s.contact, outcome)
        speakEnd(s, outcome)
    }

    private fun outcomeFor(s: Session, state: Call.State?): CallOutcome {
        s.outcome?.let { return it }
        if (s.connectedAtElapsed > 0L) return CallOutcome.COMPLETED
        // L'appelant a raccroche avant l'appui de l'enfant.
        if (s.direction == CallDirection.CONTACT_TO_CHILD) return CallOutcome.CANCELLED
        val reason = try {
            s.call.getReason()
        } catch (t: Throwable) {
            null
        }
        return when (reason) {
            Reason.Declined -> CallOutcome.DECLINED
            Reason.Busy -> CallOutcome.BUSY
            Reason.NotAnswered, Reason.TemporarilyUnavailable, Reason.NoResponse, Reason.DoNotDisturb ->
                CallOutcome.NO_ANSWER
            Reason.None, null -> if (state == Call.State.Error) CallOutcome.NETWORK_ERROR else CallOutcome.NO_ANSWER
            else -> CallOutcome.NETWORK_ERROR
        }
    }

    /** Ended for 3 seconds, then Idle (unless something else happened meanwhile). */
    private fun publishEnded(contact: Contact?, outcome: CallOutcome) {
        val ended = CallUiState.Ended(contact, outcome)
        _state.value = ended
        main.postDelayed({
            if (_state.value === ended && current == null) {
                _state.value = CallUiState.Idle
                clearLinphoneHistory()
            }
        }, ENDED_DISPLAY_MS)
    }

    private fun speakEnd(s: Session, outcome: CallOutcome) {
        if (s.isVerification) return
        val name = s.contact.displayName
        val text = when {
            outcome == CallOutcome.NOT_VERIFIED -> NOT_WORKING_TEXT
            s.direction != CallDirection.CHILD_TO_CONTACT -> null
            outcome == CallOutcome.NO_ANSWER || outcome == CallOutcome.DECLINED || outcome == CallOutcome.BUSY ->
                "$name n'a pas répondu, on réessaiera plus tard"
            outcome == CallOutcome.NETWORK_ERROR -> failedText(name)
            else -> null
        } ?: return
        speak(text)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun appendLog(
        atEpochMs: Long,
        contact: Contact?,
        sipAddress: String,
        direction: CallDirection,
        outcome: CallOutcome,
        durationSeconds: Long,
    ) {
        try {
            callLog.append(CallLogEntry(atEpochMs, contact?.id, redactAddress(sipAddress), direction, outcome, durationSeconds))
        } catch (t: Throwable) {
            Log.e(TAG, "Cannot write the call log", t)
        }
    }

    /** Never store an IP literal, even one sent by an unknown caller as its domain. */
    private fun redactAddress(address: String): String {
        val host = address.substringAfter('@', "")
        return if (IPV4.matches(host)) address.substringBefore('@') + "@ip-masquee" else address
    }

    private fun speak(text: String) {
        try {
            prompts.play(null, text)
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot play prompt", t)
        }
    }

    private fun denyText(reason: DenyReason, name: String): String = when (reason) {
        DenyReason.OUTSIDE_CALL_HOURS, DenyReason.PAUSED -> "$name dort, on l'appellera demain"
        DenyReason.TOO_MANY_ATTEMPTS -> "On a déjà beaucoup appelé $name, on réessaiera plus tard"
        DenyReason.NOT_WHITELISTED, DenyReason.NOT_PERMITTED, DenyReason.BUSY -> "On ne peut pas appeler $name maintenant"
    }

    private fun failedText(name: String) = "On n'a pas réussi à appeler $name, on réessaiera plus tard"

    private fun clearLinphoneHistory() {
        // Notre historique (CallLogRepository) est la seule trace gardee.
        try {
            core?.clearCallLogs()
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot clear Linphone call logs", t)
        }
    }

    private fun mapRegistration(state: LinphoneRegistrationState?): RegistrationState = when (state) {
        LinphoneRegistrationState.Ok -> RegistrationState.OK
        LinphoneRegistrationState.Progress -> RegistrationState.IN_PROGRESS
        LinphoneRegistrationState.Refreshing ->
            if (_registration.value == RegistrationState.OK) RegistrationState.OK else RegistrationState.IN_PROGRESS
        LinphoneRegistrationState.Failed -> RegistrationState.FAILED
        else -> RegistrationState.NONE
    }

    private fun ringTimeoutMs(): Long = settings.settings.value.ringTimeoutSeconds.coerceAtLeast(5) * 1000L

    private fun gateTimeoutMs(): Long = settings.settings.value.zrtpGateTimeoutSeconds.coerceAtLeast(3) * 1000L

    private fun schedule(s: Session, delayMs: Long, block: () -> Unit): Runnable {
        val r = Runnable { if (!s.ended) guarded("timer") { block() } }
        s.timers += r
        main.postDelayed(r, delayMs)
        return r
    }

    private fun sameCall(a: Call, b: Call): Boolean = a === b || a.getNativePointer() == b.getNativePointer()

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            guarded("main") { block() }
        } else {
            main.post { guarded("main") { block() } }
        }
    }

    /** Any unexpected exception closes capture and hangs up (fail closed), instead of crashing. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "Error in $what, failing closed", t)
            failClosed()
        }
    }

    private fun failClosed() {
        try {
            mediaGuard.blockCapture()
        } catch (t: Throwable) {
            Log.e(TAG, "blockCapture failed", t)
        }
        val s = current ?: return
        if (s.ended) return
        s.outcome = s.outcome ?: CallOutcome.NETWORK_ERROR
        closeCapture(s)
        terminate(s)
    }

    private companion object {
        const val TAG = "Tablette/Call"
        const val CONFIG_FILE = "linphonerc"
        const val ZRTP_CACHE_FILE = "zrtp-secrets.db"
        const val GATE_TICK_MS = 500L
        const val ENDED_DISPLAY_MS = 3_000L
        const val FORCE_FINISH_MS = 5_000L
        const val INVALID_ADDRESS = "(adresse invalide)"
        const val GOODBYE_SOON_TEXT = "On va bientôt dire au revoir"
        const val NOT_WORKING_TEXT = "L'appel n'a pas marché, on réessaiera plus tard"

        /**
         * false (default, docs/securite.md 3.4 as specified): when an open ZRTP gate drops, capture is
         * cut and the call is hung up at once; video added mid-call by the remote is refused.
         * true: capture is cut at once, then the call gets zrtpGateTimeoutSeconds to pass the gate again
         * (cache mismatch still hangs up at once), and video added mid-call is accepted while the gate is
         * open. Needed if a locked iPhone that adds video after unlocking must keep working (to test).
         */
        const val REGATE_INSTEAD_OF_HANGUP = false

        val END_STATES = setOf(Call.State.End, Call.State.Error, Call.State.Released)
        val SIP_USER = Regex("^[A-Za-z0-9._+\\-]+$")
        val SIP_DOMAIN = Regex("^[A-Za-z0-9.\\-]+$")
        val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    }
}
