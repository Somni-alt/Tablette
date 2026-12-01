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
 * - Brought to front by the Ringer's full-screen intent: the UI simply shows the engine state.
 * - Without Device Owner (emulator), the policies are skipped by the kiosk module: no crash.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Le bouton Retour ne fait rien (l'admin gere son propre retour avec BackHandler).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })
        // Pas de capture d'ecran de l'appel (securite 3.13). Laisse en debug pour les captures de dev.
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        if (!AppGraph.isInitialized) {
            Log.e(TAG, "AppGraph not initialized: showing the error screen")
            setContent { TabletteTheme { NotReadyScreen() } }
            return
        }

        applyPoliciesInBackground()
        startCallService()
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
        // onResume suit toujours onCreate : c'est ici qu'on (re)verrouille, y compris au retour de maintenance.
        if (AppGraph.isInitialized) safely("enterLockTask") { AppGraph.kiosk.enterLockTask(this) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Notification plein ecran du Ringer : rien a faire, l'ecran suit deja l'etat du moteur.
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

    private fun startCallService() {
        try {
            startForegroundService(Intent(this, CallService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start CallService", e)
        }
    }

    /**
     * FLAG_KEEP_SCREEN_ON only during Outgoing / Incoming / Verifying / InCall.
     * Volume keys drive the call stream once the call is picked up (Linphone plays call audio as
     * voice communication; without androidx.media the SDK does not switch the audio mode itself).
     */
    private fun keepScreenOnDuringCalls() {
        lifecycleScope.launch {
            AppGraph.callEngine.state.collect { state ->
                val inCall = state is CallUiState.Outgoing || state is CallUiState.Incoming ||
                    state is CallUiState.Verifying || state is CallUiState.InCall
                if (inCall) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                val pickedUp = state is CallUiState.Outgoing || state is CallUiState.Verifying ||
                    state is CallUiState.InCall
                volumeControlStream =
                    if (pickedUp) AudioManager.STREAM_VOICE_CALL else AudioManager.USE_DEFAULT_STREAM_TYPE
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
