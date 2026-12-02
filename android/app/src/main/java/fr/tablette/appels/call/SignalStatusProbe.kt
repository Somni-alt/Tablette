package fr.tablette.appels.call

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.SIGNAL_PACKAGE
import fr.tablette.appels.core.SignalStatus

/**
 * Computes SignalStatus for the admin screen and the child screens. Reads only local state
 * (package manager, permissions, address book). Call off the main thread (contacts queries).
 */
class SignalStatusProbe(context: Context, private val launcher: SignalLauncher) {

    private val app = context.applicationContext

    fun compute(contacts: List<Contact>, nowMs: Long, runtimeError: String?): SignalStatus {
        val pkg = signalPackage()
        val installed = pkg != null && launcher.isSignalInstalled()
        val ageDays = pkg?.let { SignalUpdater.buildAgeDays(nowMs, it.lastUpdateTime, it.firstInstallTime) }
        val canReadContacts = granted(Manifest.permission.READ_CONTACTS)
        val rows = contacts.associate { c ->
            val found = installed && canReadContacts && try {
                launcher.findVideoCallRowId(c.phoneNumber) != null
            } catch (e: Exception) {
                false
            }
            c.id to found
        }
        val status = SignalStatus(
            installed = installed,
            versionName = pkg?.versionName,
            buildAgeDays = ageDays,
            notificationAccess = notificationAccess(),
            canReturnToForeground = canDrawOverlays(),
            canPlaceCalls = granted(Manifest.permission.CALL_PHONE),
            videoCallRowFound = rows,
        )
        return status.copy(lastError = firstProblem(status, canReadContacts, runtimeError))
    }

    /** The most important problem, in French, or null when everything is fine. */
    private fun firstProblem(s: SignalStatus, canReadContacts: Boolean, runtimeError: String?): String? = when {
        !s.installed -> "Signal n'est pas installé"
        !s.notificationAccess -> "Accès aux notifications non accordé : les appels entrants ne marchent pas"
        !s.canPlaceCalls -> "Permission « appels téléphoniques » manquante : l'enfant ne peut pas appeler"
        !s.canReturnToForeground ->
            "Autorisation de superposition manquante : retour à l'écran après l'appel impossible, appels bloqués"
        !canReadContacts -> "Permission « contacts » manquante"
        runtimeError != null -> runtimeError
        else -> SignalUpdater.statusAlert(app, s.buildAgeDays)
    }

    private fun signalPackage(): PackageInfo? = try {
        app.packageManager.getPackageInfo(SIGNAL_PACKAGE, PackageManager.PackageInfoFlags.of(0))
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "Cannot read the Signal package", e)
        null
    }

    private fun notificationAccess(): Boolean = try {
        app.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(ComponentName(app, SignalNotificationListener::class.java)) == true
    } catch (e: Exception) {
        false
    }

    private fun canDrawOverlays(): Boolean = try {
        Settings.canDrawOverlays(app)
    } catch (e: Exception) {
        false
    }

    private fun granted(permission: String): Boolean =
        app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "Tablette/SignalStatus"
    }
}
