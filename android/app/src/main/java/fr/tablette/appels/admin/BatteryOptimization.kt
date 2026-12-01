package fr.tablette.appels.admin

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Exemption de l'optimisation de batterie, pour garder la connexion SIP en veille
 * (docs/architecture.md 4.3). Sert a la liste de controle du mode administrateur.
 *
 * Le dialogue est fourni par les Reglages d'Android, masques et bloques par le mode verrouille :
 * l'ouvrir avec DevicePolicyKiosk.enterMaintenance(activity, BatteryOptimization.requestIntent(activity)).
 */
object BatteryOptimization {

    fun isIgnoring(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Tablette familiale dediee : l'exemption est justifiee (appels entrants en veille). */
    @SuppressLint("BatteryLife")
    fun requestIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
}
