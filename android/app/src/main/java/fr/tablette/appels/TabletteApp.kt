package fr.tablette.appels

import android.app.Application
import android.util.Log
import fr.tablette.appels.admin.CaptureWatchdog
import fr.tablette.appels.admin.DevicePolicyKiosk
import fr.tablette.appels.admin.DevicePolicyMediaGuard
import fr.tablette.appels.call.SignalCallEngine
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.rules.DefaultRulesEngine
import fr.tablette.appels.storage.FileAdminLog
import fr.tablette.appels.storage.FileCallLogRepository
import fr.tablette.appels.storage.FileContactRepository
import fr.tablette.appels.storage.FilePinStore
import fr.tablette.appels.storage.FileSettingsRepository
import fr.tablette.appels.storage.LegacyCleanup
import fr.tablette.appels.storage.Pbkdf2PinManager
import fr.tablette.appels.ui.PromptPlayerImpl
import kotlin.system.exitProcess

/**
 * Assembles AppGraph once per process (main thread).
 *
 * Order matters:
 * 1. MediaGuard first: its constructor blocks camera and microphone, so the locks come back
 *    after any crash or restart, before anything else runs (docs/securite.md 3.5).
 * 2. Uncaught exception handler: blocks capture again before the process dies.
 * 3. Removal of the Linphone version's leftovers (SIP credentials), storage, rules, kiosk, voice.
 *    adminLog is assigned before the kiosk: DevicePolicyKiosk may resume or close an interrupted
 *    Signal setup in its constructor and writes the admin log.
 * 4. Signal call engine LAST: AppGraph.isInitialized checks callEngine only.
 * 5. Camera/microphone watchdog.
 *
 * If assembly fails, AppGraph stays "not initialized": MainActivity shows NotReadyScreen
 * and CallService does not start the engine. No crash loop.
 */
class TabletteApp : Application() {

    private var watchdog: CaptureWatchdog? = null

    override fun onCreate() {
        super.onCreate()

        val guard = DevicePolicyMediaGuard(this)
        AppGraph.mediaGuard = guard
        installCrashGuard()

        try {
            assemble()
        } catch (e: Exception) {
            Log.e(TAG, "AppGraph assembly failed: app stays offline", e)
            safely("blockCapture") { guard.blockCapture() }
            return
        }
        startWatchdog()
    }

    private fun assemble() {
        val dir = filesDir

        // Version Linphone : mot de passe SIP en clair, configuration et cache ZRTP. Ne leve jamais.
        LegacyCleanup.deleteObsoleteFiles(dir)
        safely("deleteSharedPreferences") { deleteSharedPreferences(OLD_ZRTP_TRUST_PREFS) }

        AppGraph.contacts = FileContactRepository(dir)
        AppGraph.settings = FileSettingsRepository(dir)
        AppGraph.callLog = FileCallLogRepository(dir)
        AppGraph.adminLog = FileAdminLog(dir)
        AppGraph.pins = Pbkdf2PinManager(FilePinStore(dir))
        AppGraph.rules = DefaultRulesEngine(AppGraph.contacts, AppGraph.settings)

        // Les regles du gestionnaire sont appliquees par MainActivity, hors du fil principal.
        AppGraph.kiosk = DevicePolicyKiosk(this)
        // Synthese vocale initialisee dans le constructeur : fil principal.
        AppGraph.prompts = PromptPlayerImpl(this)

        // En dernier : AppGraph.isInitialized ne regarde que callEngine.
        AppGraph.callEngine = SignalCallEngine(
            context = this,
            contacts = AppGraph.contacts,
            settings = AppGraph.settings,
            rules = AppGraph.rules,
            callLog = AppGraph.callLog,
            mediaGuard = AppGraph.mediaGuard,
            prompts = AppGraph.prompts,
            adminLog = AppGraph.adminLog,
        )
    }

    /** Camera or microphone used without authorisation: hang up, lock again, tell both parents. */
    private fun startWatchdog() {
        val w = CaptureWatchdog(
            context = this,
            guard = AppGraph.mediaGuard,
            onViolation = { details ->
                safely("hangUp") { AppGraph.callEngine.hangUp() }
                safely("blockCapture") { AppGraph.mediaGuard.blockCapture() }
                safely("adminLog") { AppGraph.adminLog.append("système", "violation caméra/micro", details) }
            },
            // Sert seulement a formuler le message du journal ("hors appel" ou "pendant un appel").
            callInProgress = {
                when (AppGraph.callEngine.state.value) {
                    is CallUiState.Outgoing, is CallUiState.InCall -> true
                    else -> false
                }
            },
        )
        watchdog = w
        w.start()
    }

    /** Fail closed: camera and microphone are locked again before the process dies. */
    private fun installCrashGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                AppGraph.mediaGuard.blockCapture()
            } catch (t: Throwable) {
                Log.e(TAG, "blockCapture failed in the crash handler", t)
            }
            if (previous != null) previous.uncaughtException(thread, error) else exitProcess(10)
        }
    }

    private inline fun safely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "$label failed", e)
        }
    }

    private companion object {
        const val TAG = "Tablette/App"
        /** SharedPreferences of the Linphone version's ZRTP trust (call/ZrtpGate.kt, removed). */
        const val OLD_ZRTP_TRUST_PREFS = "zrtp_trust"
    }
}
