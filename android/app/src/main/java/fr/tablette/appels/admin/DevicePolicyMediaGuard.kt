package fr.tablette.appels.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.media.AudioManager
import android.os.UserManager
import android.util.Log
import fr.tablette.appels.core.MediaGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Verrous systeme de la camera et du micro (docs/securite.md 3.5).
 *
 * - Ils valent pour toutes les applis, Signal compris : c'est ce qui empeche Signal d'ouvrir la
 *   camera ou le micro sans l'appui de l'enfant.
 * - Etat par defaut : bloque (des la construction).
 * - Leves seulement juste apres l'appui de l'enfant sur un bouton vert (appeler ou repondre).
 * - Seule cette classe appelle DevicePolicyManager.setCameraDisabled.
 * - Sans role de gestionnaire (developpement) : les verrous du systeme sont ignores et seul
 *   l'etat change. La coupure du micro par AudioManager reste appliquee (elle ne demande pas
 *   le role de gestionnaire) pour que le deroule d'appel se comporte comme sur la tablette.
 *
 * blockCapture() a appeler aussi a chaque fin d'appel, a chaque delai depasse, dans onDestroy et
 * dans le gestionnaire d'exceptions.
 */
class DevicePolicyMediaGuard(context: Context) : MediaGuard {

    private val app = context.applicationContext
    private val dpm: DevicePolicyManager? = app.getSystemService(DevicePolicyManager::class.java)
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private val admin = KidDeviceAdminReceiver.component(app)

    private val _captureAllowed = MutableStateFlow(false)
    override val captureAllowed: StateFlow<Boolean> = _captureAllowed.asStateFlow()

    init {
        if (deviceOwnerDpm() == null) {
            Log.w(TAG, "Pas gestionnaire de l'appareil : verrous camera et micro du systeme indisponibles")
        }
        blockCapture()
    }

    @Synchronized
    override fun blockCapture() {
        // D'abord l'etat : le chien de garde considere toute capture comme interdite des maintenant.
        _captureAllowed.value = false
        setMicrophoneMuted(true)
        val dpm = deviceOwnerDpm() ?: return
        try {
            dpm.setCameraDisabled(admin, true)
        } catch (e: Exception) {
            Log.e(TAG, "Impossible de couper la camera", e)
        }
        try {
            dpm.addUserRestriction(admin, UserManager.DISALLOW_UNMUTE_MICROPHONE)
        } catch (e: Exception) {
            Log.e(TAG, "Impossible de couper le micro", e)
        }
    }

    /**
     * Appele seulement juste apres l'appui de l'enfant sur un bouton vert, avant de lancer l'appel
     * Signal ou d'envoyer sa reponse (docs/securite.md 3.5).
     */
    @Synchronized
    override fun allowCapture() {
        val dpm = deviceOwnerDpm()
        if (dpm != null) {
            // La restriction d'abord : tant qu'elle est posee, Android refuse de reactiver le micro.
            try {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_UNMUTE_MICROPHONE)
            } catch (e: Exception) {
                Log.e(TAG, "Impossible de lever le verrou du micro", e)
            }
            try {
                dpm.setCameraDisabled(admin, false)
            } catch (e: Exception) {
                Log.e(TAG, "Impossible de lever le verrou de la camera", e)
            }
        } else {
            Log.w(TAG, "Pas gestionnaire de l'appareil : capture autorisee sans verrou systeme a lever")
        }
        setMicrophoneMuted(false)
        // En dernier : la capture n'est permise qu'une fois les verrous leves.
        _captureAllowed.value = true
    }

    private fun setMicrophoneMuted(muted: Boolean) {
        try {
            audio?.isMicrophoneMute = muted
        } catch (e: Exception) {
            Log.w(TAG, "Coupure du micro par AudioManager impossible", e)
        }
    }

    private fun deviceOwnerDpm(): DevicePolicyManager? {
        val dpm = dpm ?: return null
        return try {
            if (dpm.isDeviceOwnerApp(app.packageName)) dpm else null
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        const val TAG = "TabletteMedia"
    }
}
