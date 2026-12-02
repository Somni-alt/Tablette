package fr.tablette.appels.admin

import android.content.Context
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import fr.tablette.appels.core.MediaGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Chien de garde de la camera et du micro (docs/securite.md 3.5).
 *
 * Les verrous de DevicePolicyMediaGuard valent pour toutes les applis, Signal compris. Tant que
 * guard.captureAllowed est faux (pas d'appui de l'enfant sur un bouton vert), une violation est
 * signalee quand :
 * - une camera est ouverte, par n'importe quelle appli (Signal, la notre ou une autre) ;
 * - un enregistrement audio actif n'est pas muet : le micro n'est pas coupe par le systeme
 *   (verrou leve sans autorisation).
 *
 * Toleree : une capture audio pendant que le micro est coupe par le systeme (elle n'enregistre
 * que du silence) ; Signal peut par exemple preparer son audio pendant la sonnerie, avant l'appui
 * de l'enfant. Pendant un appel autorise (captureAllowed vrai), rien n'est signale.
 *
 * callInProgress sert seulement a formuler le message du journal ("hors appel" ou "pendant un
 * appel"). Il peut renvoyer vrai pendant les etats Outgoing, Incoming et InCall du moteur d'appel.
 *
 * Apres chaque retour a l'etat bloque, on laisse RELEASE_GRACE_MS a la camera et au micro pour
 * se fermer (test T10 : moins de 2 secondes), puis on reverifie.
 *
 * onViolation est appele sur le fil principal, au plus une fois toutes les VIOLATION_DEBOUNCE_MS.
 * Le chien de garde reapplique aussi les verrous (guard.blockCapture()) avant de l'appeler.
 * Les messages sont en francais : ils sont destines au journal d'administration.
 */
class CaptureWatchdog(
    context: Context,
    private val guard: MediaGuard,
    private val onViolation: (String) -> Unit,
    private val callInProgress: () -> Boolean = { false },
) {
    private val app = context.applicationContext
    private val cameraManager: CameraManager? = app.getSystemService(CameraManager::class.java)
    private val audioManager: AudioManager? = app.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    // Etat touche uniquement sur le fil principal.
    private var running = false
    private var scope: CoroutineScope? = null
    private val openCameras = mutableSetOf<String>()
    private var recordings: List<AudioRecordingConfiguration> = emptyList()
    private var blockedAtMs = 0L
    private var lastViolationMs = 0L

    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) {
            openCameras += cameraId
            if (mustBeIdle()) violation("Caméra ouverte sans autorisation (caméra $cameraId)")
        }

        override fun onCameraAvailable(cameraId: String) {
            openCameras -= cameraId
        }
    }

    private val audioCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>?) {
            recordings = configs.orEmpty().toList()
            checkAudio()
        }
    }

    private val recheckAfterGrace = Runnable {
        if (!mustBeIdle()) return@Runnable
        if (openCameras.isNotEmpty()) violation("Caméra encore ouverte après la fin de l'autorisation")
        checkAudio()
    }

    fun start() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { start() }
            return
        }
        if (running) return
        running = true
        try {
            cameraManager?.registerAvailabilityCallback(cameraCallback, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Surveillance de la camera impossible", e)
        }
        audioManager?.let { audio ->
            try {
                audio.registerAudioRecordingCallback(audioCallback, handler)
                recordings = audio.activeRecordingConfigurations.toList()
            } catch (e: Exception) {
                Log.e(TAG, "Surveillance du micro impossible", e)
            }
        }
        // La valeur courante arrive tout de suite : un premier controle a lieu apres le delai de grace.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { s ->
            s.launch {
                guard.captureAllowed.collect { allowed -> if (!allowed) onBlocked() }
            }
        }
        Log.i(TAG, "Chien de garde demarre")
    }

    fun stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { stop() }
            return
        }
        if (!running) return
        running = false
        scope?.cancel()
        scope = null
        handler.removeCallbacks(recheckAfterGrace)
        try {
            cameraManager?.unregisterAvailabilityCallback(cameraCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Desinscription camera impossible", e)
        }
        try {
            audioManager?.unregisterAudioRecordingCallback(audioCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Desinscription micro impossible", e)
        }
        openCameras.clear()
        recordings = emptyList()
        Log.i(TAG, "Chien de garde arrete")
    }

    private fun onBlocked() {
        blockedAtMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(recheckAfterGrace)
        handler.postDelayed(recheckAfterGrace, RELEASE_GRACE_MS)
    }

    /** Vrai quand aucune capture n'est permise et que le delai de fermeture est passe. */
    private fun mustBeIdle(): Boolean =
        running &&
            !guard.captureAllowed.value &&
            SystemClock.elapsedRealtime() - blockedAtMs >= RELEASE_GRACE_MS

    private fun checkAudio() {
        if (!mustBeIdle()) return
        // Une capture "reduite au silence" par Android ne recoit aucun son.
        if (recordings.none { !it.isClientSilenced }) return
        val micMutedBySystem = try {
            audioManager?.isMicrophoneMute == true
        } catch (e: Exception) {
            false
        }
        // Micro coupe par le systeme : la capture n'enregistre que du silence, toleree.
        if (micMutedBySystem) return
        val inCall = try {
            callInProgress()
        } catch (e: Exception) {
            false
        }
        violation(
            if (inCall) {
                "Micro actif pendant un appel avant l'autorisation (micro non coupé par le système)"
            } else {
                "Micro actif hors appel (micro non coupé par le système)"
            },
        )
    }

    private fun violation(reason: String) {
        val now = SystemClock.elapsedRealtime()
        Log.w(TAG, "Violation : $reason")
        if (lastViolationMs != 0L && now - lastViolationMs < VIOLATION_DEBOUNCE_MS) return
        lastViolationMs = now
        try {
            guard.blockCapture() // reaffirme les verrous (l'etat est deja "bloque")
        } catch (e: Exception) {
            Log.e(TAG, "Reapplication des verrous impossible", e)
        }
        onViolation(reason)
    }

    private companion object {
        const val TAG = "TabletteWatchdog"
        const val RELEASE_GRACE_MS = 2_000L
        const val VIOLATION_DEBOUNCE_MS = 3_000L
    }
}
