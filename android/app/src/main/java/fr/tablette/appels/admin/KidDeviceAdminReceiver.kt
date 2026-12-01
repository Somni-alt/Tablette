package fr.tablette.appels.admin

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Composant d'administration de l'appareil (Device Owner).
 *
 * Installation en developpement :
 *   adb shell dpm set-device-owner fr.tablette.appels/.admin.KidDeviceAdminReceiver
 *
 * Les regles ne sont PAS appliquees ici : un recepteur tourne en arriere-plan et le role de
 * gestionnaire n'est pas toujours actif quand ce message arrive. Elles sont appliquees par
 * DevicePolicyKiosk.applyPolicies() au demarrage de l'application et par PolicyComplianceActivity.
 */
class KidDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i(TAG, "Administration de l'appareil activee")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.w(TAG, "Administration de l'appareil desactivee")
    }

    override fun onLockTaskModeEntering(context: Context, intent: Intent, pkg: String) {
        Log.i(TAG, "Entree en mode verrouille")
    }

    override fun onLockTaskModeExiting(context: Context, intent: Intent) {
        Log.i(TAG, "Sortie du mode verrouille")
    }

    companion object {
        private const val TAG = "TabletteAdmin"

        /** Composant a passer a toutes les methodes de DevicePolicyManager. */
        fun component(context: Context): ComponentName =
            ComponentName(context.applicationContext, KidDeviceAdminReceiver::class.java)
    }
}
