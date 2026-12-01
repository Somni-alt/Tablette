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
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.LogCollectionState
import org.linphone.core.LogLevel
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason
import org.linphone.core.TransportType
import org.linphone.core.ZrtpPeerStatus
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
 * - the contact is re-read at every evaluation: removed, address changed, right withdrawn or no
 *   longer verified (Contact.zrtpVerifiedOnce) closes everything and hangs up;
 * - capture is open only in StreamsRunning: any other state (update, pause, resume...) closes it
 *   at once, and it reopens only at the next StreamsRunning if the gate still passes with the
 *   same SAS as when it first opened;
 * - every end of call blocks capture again (MediaGuard) and writes a CallLogEntry (no IP).
 *
 * The engine never speaks to the child: the UI (ui/ChildScreens.kt, ui/Labels.kt) owns every
 * spoken prompt, driven by CallUiState (Ended outcomes, deny voices, the 1-minute warning).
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
    private val ringer: Ringer,
) : CallEngine {

    private val main = Handler(Looper.getMainLooper())

    /** Addresses that left the whitelist (see retireAddress). No secret here. */
    private val trustPrefs = context.getSharedPreferences(TRUST_PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow<CallUiState>(CallUiState.Idle)
    override val state: StateFlow<CallUiState> = _state.asStateFlow()

    private val _registration = MutableStateFlow(RegistrationState.NONE)
    override val registration: StateFlow<RegistrationState> = _registration.asStateFlow()

    /** Hardening violations found at the last start, core and account (empty = OK). For the admin screen. */
    val hardeningViolations: List<String>
        get() = coreViolations + accountViolations

    @Volatile
    private var coreViolations: List<String> = emptyList()

    @Volatile
    private var accountViolations: List<String> = emptyList()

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

        /** SAS of this call when the gate first opened: a different SAS later = new ZRTP session. */
        var openedToken: String? = null

        /** The gate was open, a state change closed capture: reopen only at the next StreamsRunning. */
        var reopenPending = false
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
        onMain { stopInternal() }
    }

    private fun stopInternal() {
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
            // Contact retire, adresse changee ou droit retire pendant la sonnerie : on refuse.
            val stored = contacts.findById(s.contact.id)
            if (!ContactCheck.stillAllowed(stored, remoteAddressOf(call), s.direction, false) ||
                stored?.zrtpVerifiedOnce != true
            ) {
                Log.w(TAG, "answer() refused: contact no longer allowed or verified")
                s.outcome = CallOutcome.NOT_VERIFIED
                declineCall(s, Reason.TemporarilyUnavailable)
                return@onMain
            }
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
            finishVerification(s, verified, setFlag = true)
        }
    }

    /** The two halves of the SAS, as shown by current Linphone apps (split SAS), or null. */
    data class SplitSas(
        /** The tablet's half: the parent reads it aloud to the contact. */
        val local: String,
        /** Four candidates, one of which is the half shown on the contact's phone. */
        val remoteChoices: List<String>,
    )

    /** Split SAS of the current verification call, or null (no call, not ZRTP yet, old SDK behaviour). */
    fun splitAuthTokens(): SplitSas? {
        val s = current ?: return null
        if (s.ended || !s.isVerification || !s.encryptionOn) return null
        return try {
            val local = s.call.getLocalAuthenticationToken()
            val choices = s.call.getRemoteAuthenticationTokens()?.filterNotNull()?.filter { it.isNotBlank() }.orEmpty()
            if (local.isNullOrBlank() || choices.isEmpty()) null else SplitSas(local, choices)
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Admin verification with the split SAS: the parent touched the half the contact read aloud
     * ([choice]), or "none of these" (null). Linphone checks the choice itself; the contact is marked
     * verified only if Linphone then reports the SAS of THIS call as verified.
     */
    fun selectRemoteAuthToken(choice: String?) {
        onMain {
            val s = current ?: return@onMain
            if (!s.isVerification || s.ended) {
                Log.w(TAG, "selectRemoteAuthToken ignored: not a verification call")
                return@onMain
            }
            if (choice == null) {
                finishVerification(s, verified = false, setFlag = true)
                return@onMain
            }
            if (!isZrtpReady(s)) {
                Log.w(TAG, "selectRemoteAuthToken ignored: ZRTP not established")
                return@onMain
            }
            s.call.checkAuthenticationTokenSelected(choice)
            val verified = s.call.getAuthenticationTokenVerified()
            // Le SDK a deja positionne le drapeau du cache : ne pas le reecrire.
            finishVerification(s, verified, setFlag = false)
        }
    }

    private fun isZrtpReady(s: Session): Boolean =
        s.encryptionOn &&
            s.call.getCurrentParams().getMediaEncryption() == MediaEncryption.ZRTP &&
            s.call.getAuthenticationToken() != null

    /** Ends a verification call: ZRTP cache flag (if [setFlag]), contact flag, hang up. */
    private fun finishVerification(s: Session, verified: Boolean, setFlag: Boolean) {
        val zrtpReady = isZrtpReady(s)
        if (verified && !zrtpReady) {
            Log.w(TAG, "Verification ignored: ZRTP not established")
            return
        }
        if (setFlag && zrtpReady) s.call.setAuthenticationTokenVerified(verified)
        contacts.findById(s.contact.id)?.let { contacts.upsert(it.copy(zrtpVerifiedOnce = verified)) }
        Log.i(TAG, "Contact ${s.contact.id} marked verified=$verified")
        s.outcome = if (verified) CallOutcome.COMPLETED else CallOutcome.NOT_VERIFIED
        closeCapture(s)
        terminate(s)
    }

    // -----------------------------------------------------------------------
    // Verified devices (ZRTP cache)
    // -----------------------------------------------------------------------

    /**
     * Forgets every device verified in person: ends any call, stops the core, deletes Linphone's ZRTP
     * cache, clears Contact.zrtpVerifiedOnce on every contact, then restarts. Use it when a contact's
     * phone is lost or stolen, and before trusting an address that was already used (see
     * [mustForgetBeforeTrusting]). The ZRTP API has no way to forget one device only.
     * Main thread only (admin screens). Returns false if the cache file could not be deleted.
     */
    fun forgetVerifiedDevices(): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) { "forgetVerifiedDevices: main thread only" }
        var deleted = false
        try {
            stopInternal()
            deleted = deleteZrtpCache()
            for (c in contacts.contacts.value) {
                if (c.zrtpVerifiedOnce) contacts.upsert(c.copy(zrtpVerifiedOnce = false))
            }
            if (deleted) trustPrefs.edit().remove(KEY_RETIRED).apply()
        } catch (t: Throwable) {
            Log.e(TAG, "forgetVerifiedDevices failed", t)
            mediaGuard.blockCapture()
        }
        start()
        return deleted
    }

    /**
     * Remembers that [sipAddress] left the whitelist (contact removed or address changed). The ZRTP
     * cache may still trust a device for it: if it comes back, every device must be forgotten first.
     */
    fun retireAddress(sipAddress: String) {
        val normalized = SipAddresses.normalize(sipAddress) ?: return
        val retired = trustPrefs.getStringSet(KEY_RETIRED, emptySet()).orEmpty()
        trustPrefs.edit().putStringSet(KEY_RETIRED, retired + normalized).apply()
    }

    /**
     * True if [sipAddress] may still be trusted by an old device in the ZRTP cache: it left the
     * whitelist before, or the cache already knows it (or the cache cannot be read).
     * Then [forgetVerifiedDevices] must run before this address is (re)added to the whitelist.
     */
    fun mustForgetBeforeTrusting(sipAddress: String): Boolean {
        val normalized = SipAddresses.normalize(sipAddress) ?: return true
        if (normalized in trustPrefs.getStringSet(KEY_RETIRED, emptySet()).orEmpty()) return true
        // Sans moteur demarre, le cache ne peut pas etre interroge : seul un cache absent est sur.
        val c = core ?: return zrtpCacheFiles().any { it.exists() }
        return try {
            c.getZrtpStatus(normalized) != ZrtpPeerStatus.Unknown
        } catch (t: Throwable) {
            true
        }
    }

    private fun zrtpCacheFiles(): List<File> =
        listOf("", "-journal", "-wal", "-shm").map { File(context.filesDir, ZRTP_CACHE_FILE + it) }

    private fun deleteZrtpCache(): Boolean {
        var ok = true
        for (f in zrtpCacheFiles()) {
            if (f.exists() && !f.delete()) ok = false
        }
        Log.i(TAG, "ZRTP cache deleted: $ok")
        return ok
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
        if (!checkHardening(c, started = false)) return

        c.addListener(listener)
        if (c.start() != 0) {
            Log.e(TAG, "core.start() failed")
            _registration.value = RegistrationState.FAILED
            return
        }
        coreStarted = true
        // start() relit la configuration : on remet ce qu'elle a pu retablir (sonnerie, User-Agent).
        val afterStartNotes = LinphoneHardening.reapplyAfterStart(c)
        afterStartNotes.forEach { Log.w(TAG, "Hardening note: $it") }
        hardeningNotes = hardeningNotes + afterStartNotes
        // Seconde verification : start() relit la configuration.
        if (!checkHardening(c, started = true)) {
            c.removeListener(listener)
            c.stop()
            coreStarted = false
            return
        }
        selectFrontCamera(c)
        selectDefaultOutput(c)
        configureAccount(c)
        clearLinphoneHistory()
    }

    private fun checkHardening(c: Core, started: Boolean): Boolean {
        val violations = LinphoneHardening.verify(c, started)
        coreViolations = violations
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
        params.setMwiServerAddress(null)
        params.setVoicemailAddress(null)
        params.setLimeServerUrl(null)
        params.setConferenceFactoryAddress(null)
        params.setAudioVideoConferenceFactoryAddress(null)
        c.addAuthInfo(factory.createAuthInfo(cfg.username, null, cfg.password, null, null, cfg.domain))
        val account = c.createAccount(params)
        if (c.addAccount(account) != 0) {
            Log.e(TAG, "addAccount failed")
            _registration.value = RegistrationState.FAILED
            return
        }
        // Reglages du compte relus apres l'ajout (securite 3.3) : refus de s'enregistrer si l'un differe.
        accountViolations = LinphoneHardening.verifyAccount(account)
        if (accountViolations.isNotEmpty()) {
            accountViolations.forEach { Log.e(TAG, "Account hardening violation: $it") }
            c.clearAccounts()
            c.clearAllAuthInfo()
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
        // Porte fermee : coupures Linphone reappliquees a chaque etat (flux reconstruits, reprise...).
        if (!s.gateOpen) muteCall(s.call)
        // Reevaluation a chaque changement d'etat (mise a jour, reprise, pause...) : hors
        // StreamsRunning, evaluateGate coupe tout.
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
        // Contact pas (ou plus) verifie en personne : la porte refuserait l'appel, on ne sonne pas.
        if (!contact.zrtpVerifiedOnce) {
            refuseIncoming(call, address, contact, Reason.TemporarilyUnavailable, CallOutcome.NOT_VERIFIED, "not verified")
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
                return
            }
            // Contact pas (ou plus) verifie en personne : la porte refuserait l'appel, on n'appelle pas.
            if (contacts.findById(contact.id)?.zrtpVerifiedOnce != true) {
                Log.i(TAG, "Outgoing call to ${contact.id} refused: device not verified")
                appendLog(now, contact, contact.sipAddress, CallDirection.CHILD_TO_CONTACT, CallOutcome.NOT_VERIFIED, 0)
                publishEnded(contact, CallOutcome.NOT_VERIFIED)
                return
            }
        }

        val c = core
        if (c == null || !coreStarted) {
            Log.e(TAG, "Cannot place call: engine not started")
            failBeforeCall(now, contact)
            return
        }
        val target = SipAddresses.normalize(contact.sipAddress)
        val address = target?.let { Factory.instance().createAddress(it) }
        val params = c.createCallParams(null)
        if (address == null || params == null) {
            Log.e(TAG, "Cannot place call to ${contact.id}: invalid address or parameters")
            failBeforeCall(now, contact)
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
            failBeforeCall(now, contact)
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

    private fun failBeforeCall(atEpochMs: Long, contact: Contact) {
        appendLog(atEpochMs, contact, contact.sipAddress, CallDirection.CHILD_TO_CONTACT, CallOutcome.NETWORK_ERROR, 0)
        publishEnded(contact, CallOutcome.NETWORK_ERROR)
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
        // L'avertissement vocal une minute avant est joue par l'interface (InCallScreen).
        val maxMs = settings.settings.value.maxCallMinutes.coerceAtLeast(1) * 60_000L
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
        val token = call.getAuthenticationToken()
        // Contact relu a chaque evaluation : jamais la copie gardee au debut de l'appel.
        val stored = contacts.findById(s.contact.id)
        val input = GateInput(
            isZrtp = s.encryptionOn && call.getCurrentParams().getMediaEncryption() == MediaEncryption.ZRTP,
            sasVerified = call.getAuthenticationTokenVerified(),
            cacheMismatch = call.getZrtpCacheMismatchFlag(),
            elapsedMs = SystemClock.elapsedRealtime() - s.gateStartElapsed,
            timeoutMs = gateTimeoutMs(),
            isVerificationCall = s.isVerification,
            contactAllowed = ContactCheck.stillAllowed(stored, remoteAddressOf(call), s.direction, s.isVerification),
            contactVerified = stored?.zrtpVerifiedOnce == true,
            sasChanged = s.openedToken != null && token != s.openedToken,
        )
        val decision = ZrtpGate.decide(input)
        val streamsRunning = call.getState() == Call.State.StreamsRunning
        when {
            decision == GateDecision.OPEN && streamsRunning -> if (!s.gateOpen) openCapture(s, token)
            decision == GateDecision.OPEN -> {
                // Mise a jour, pause, reprise... : tout couper tout de suite (securite 3.4), rouvrir
                // seulement au prochain StreamsRunning si la porte passe encore avec le meme code.
                if (s.gateOpen) {
                    Log.i(TAG, "Call state ${call.getState()}: capture closed until streams run again")
                    closeCapture(s)
                    s.reopenPending = true
                } else {
                    muteCall(call)
                }
            }
            s.gateOpen || s.reopenPending -> onGateDropped(s, input)
            decision == GateDecision.REJECT -> rejectCall(s, input)
            else -> muteCall(call) // WAIT : tout reste ferme, coupures reappliquees
        }
    }

    /** The gate was open and is not any more: cut everything at once (securite 3.4, T7). */
    private fun onGateDropped(s: Session, input: GateInput) {
        closeCapture(s)
        // Incoherence du cache, contact retire ou plus verifie : jamais de seconde chance.
        if (!REGATE_INSTEAD_OF_HANGUP || input.cacheMismatch || !input.contactAllowed || !input.contactVerified) {
            rejectCall(s, input)
            return
        }
        // Mode optionnel : capture deja coupee, nouvelle verification dans le delai de la porte.
        Log.w(TAG, "ZRTP gate dropped: capture closed, verifying again")
        s.reopenPending = false
        s.openedToken = null // le code sera de nouveau epingle a la reouverture
        s.gateStartElapsed = SystemClock.elapsedRealtime()
        _state.value = CallUiState.Verifying(s.contact, s.direction)
    }

    private fun rejectCall(s: Session, input: GateInput) {
        Log.w(
            TAG,
            "ZRTP gate closed the call (zrtp=${input.isZrtp}, verified=${input.sasVerified}, " +
                "mismatch=${input.cacheMismatch}, contactAllowed=${input.contactAllowed}, " +
                "contactVerified=${input.contactVerified}, sasChanged=${input.sasChanged})",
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
        if (!REGATE_INSTEAD_OF_HANGUP || !(s.gateOpen || s.reopenPending)) return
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

    private fun openCapture(s: Session, token: String?) {
        if (s.ended || s.isVerification || !s.childTapped) return
        Log.i(TAG, "ZRTP gate open: capture allowed")
        if (s.openedToken == null) s.openedToken = token
        s.reopenPending = false
        mediaGuard.allowCapture()
        val call = s.call
        routeToSpeaker(call)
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

    /** Wired headset if one is plugged in, otherwise the loudspeaker; never the earpiece. */
    private fun outputDevice(c: Core): AudioDevice? {
        val devices = c.getAudioDevices().filter { it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
        return devices.firstOrNull { it.getType() in WIRED_OUTPUTS }
            ?: devices.firstOrNull { it.getType() == AudioDevice.Type.Speaker }
    }

    private fun selectDefaultOutput(c: Core) {
        try {
            Log.i(TAG, "Audio devices: ${c.getAudioDevices().map { it.getType() }}")
            outputDevice(c)?.let { c.setDefaultOutputAudioDevice(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot select the default output device", t)
        }
    }

    private fun routeToSpeaker(call: Call) {
        try {
            val c = core ?: return
            outputDevice(c)?.let { if (call.getOutputAudioDevice()?.getId() != it.getId()) call.setOutputAudioDevice(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot route call audio to the speaker", t)
        }
    }

    /** Normalized remote address of [call], or null. */
    private fun remoteAddressOf(call: Call): String? =
        try {
            SipAddresses.normalize(call.getRemoteAddress().asStringUriOnly())
        } catch (t: Throwable) {
            null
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
    }

    private fun outcomeFor(s: Session, state: Call.State?): CallOutcome {
        s.outcome?.let { return it }
        if (s.connectedAtElapsed > 0L) return CallOutcome.COMPLETED
        val reason = try {
            s.call.getReason()
        } catch (t: Throwable) {
            null
        }
        if (s.direction == CallDirection.CONTACT_TO_CHILD) {
            // Minuteur de sonnerie de Linphone (filet de securite, 480) : sans reponse.
            if (reason == Reason.NotAnswered || reason == Reason.TemporarilyUnavailable) return CallOutcome.NO_ANSWER
            // L'appelant a raccroche avant l'appui de l'enfant.
            return CallOutcome.CANCELLED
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
        const val TRUST_PREFS = "zrtp_trust"
        const val KEY_RETIRED = "retired_addresses"

        /**
         * false (default, docs/securite.md 3.4 as specified): when an open ZRTP gate drops, capture is
         * cut and the call is hung up at once; video added mid-call by the remote is refused.
         * true: capture is cut at once, then the call gets zrtpGateTimeoutSeconds to pass the gate again
         * (cache mismatch still hangs up at once), and video added mid-call is accepted while the gate is
         * open. Needed if a locked iPhone that adds video after unlocking must keep working (to test).
         */
        const val REGATE_INSTEAD_OF_HANGUP = false

        val END_STATES = setOf(Call.State.End, Call.State.Error, Call.State.Released)
        val WIRED_OUTPUTS = setOf(AudioDevice.Type.Headset, AudioDevice.Type.Headphones)
        val SIP_USER = Regex("^[A-Za-z0-9._+\\-]+$")
        val SIP_DOMAIN = Regex("^[A-Za-z0-9.\\-]+$")
        val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    }
}
