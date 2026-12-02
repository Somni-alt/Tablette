package fr.tablette.appels.kiosk

import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import fr.tablette.appels.BuildConfig
import fr.tablette.appels.admin.DevicePolicyKiosk
import fr.tablette.appels.call.CallService
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.ui.AppRoot
import fr.tablette.appels.ui.NotReadyScreen
import fr.tablette.appels.ui.TabletteTheme
import fr.tablette.appels.ui.UserActivity
import fr.tablette.appels.ui.adminLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The only activity: permanent home screen, kept in lock task mode by the Device Owner.
 *
 * - Applies the device policies and starts CallService (never from BOOT_COMPLETED).
 * - Immersive mode, Back does nothing, screen kept on only while a call is in progress.
 * - Signal's call screen covers it during a call; the call module brings it back to the front
 *   when the call ends, and for an incoming call (our own incoming screen). The UI simply shows
 *   the engine state.
 * - Every resume re-enters lock task (this also ends the maintenance and Signal setup modes) and
 *   refreshes the Signal status (a parent may have changed a setting).
 * - Without Device Owner (emulator), the policies are skipped by the kiosk module: no crash.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Le bouton Retour ne fait rien (l'admin gere son propre retour avec BackHandler).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })
        // Pas de capture d'ecran de nos ecrans (securite 3.13). Laisse en debug pour les captures de dev.
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        if (!AppGraph.isInitialized) {
            Log.e(TAG, "AppGraph not initialized: showing the error screen")
            setContent { TabletteTheme { NotReadyScreen() } }
            return
        }

        applyPoliciesInBackground()
        startCallEngine()
        keepScreenOnDuringCalls()

        setContent {
            TabletteTheme {
                AppRoot(activity = this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (!AppGraph.isInitialized) return
        // onResume suit toujours onCreate : c'est ici qu'on (re)verrouille, y compris au retour de
        // maintenance ou du mode inscription Signal.
        safely("enterLockTask") { AppGraph.kiosk.enterLockTask(this) }
        // Un parent a pu changer une autorisation (notifications, superposition) dans les Reglages.
        safely("refreshStatus") { AppGraph.callEngine.refreshStatus() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Ramenee au premier plan par le module d'appel : rien a faire, l'ecran suit l'etat du moteur.
        setIntent(intent)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        UserActivity.touch()
    }

    /**
     * applyPolicies() can block for several seconds on its first run (permission changes for
     * other apps): run it off the main thread, then lock (it sets the lock task packages).
     * Errors are written to the admin log, once per distinct set.
     */
    private fun applyPoliciesInBackground() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                safely("applyPolicies") { AppGraph.kiosk.applyPolicies() }
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                safely("enterLockTask") { AppGraph.kiosk.enterLockTask(this@MainActivity) }
            }
            val errors = (AppGraph.kiosk as? DevicePolicyKiosk)?.lastErrors.orEmpty()
            if (errors.isNotEmpty() && errors != lastLoggedPolicyErrors) {
                lastLoggedPolicyErrors = errors
                adminLog("système", "règles du gestionnaire en échec", errors.joinToString(" ; "))
            }
        }
    }

    /**
     * Starts the foreground CallService (keeps the process alive for the Signal watch), and starts
     * the engine directly as well: start() is idempotent, and incoming calls must work even if the
     * service could not start.
     */
    private fun startCallEngine() {
        try {
            startForegroundService(Intent(this, CallService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start CallService", e)
        }
        safely("callEngine.start") { AppGraph.callEngine.start() }
    }

    /**
     * FLAG_KEEP_SCREEN_ON only during Outgoing / Incoming / InCall.
     * If our InCall screen is visible (Signal's call screen normally covers it), the volume keys
     * drive the call stream.
     */
    private fun keepScreenOnDuringCalls() {
        lifecycleScope.launch {
            AppGraph.callEngine.state.collect { state ->
                val inCall = state is CallUiState.Outgoing || state is CallUiState.Incoming ||
                    state is CallUiState.InCall
                if (inCall) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                volumeControlStream = if (state is CallUiState.InCall) {
                    AudioManager.STREAM_VOICE_CALL
                } else {
                    AudioManager.USE_DEFAULT_STREAM_TYPE
                }
            }
        }
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private inline fun safely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "$label failed", e)
        }
    }

    private companion object {
        const val TAG = "Tablette/Main"

        /** Avoids writing the same policy errors to the admin log at every activity start. */
        @Volatile
        var lastLoggedPolicyErrors: List<String> = emptyList()
    }
}
