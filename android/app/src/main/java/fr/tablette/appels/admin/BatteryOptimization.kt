package fr.tablette.appels.admin

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Exemption de l'optimisation de batterie : notre appli (surveillance des notifications de Signal,
 * mises a jour) et Signal lui-meme (reception des appels en veille). Sert a la liste de controle
 * du mode administrateur.
 *
 * Le dialogue est fourni par les Reglages d'Android, masques et bloques par le mode verrouille :
 * l'ouvrir avec DevicePolicyKiosk.enterMaintenance(activity, BatteryOptimization.requestIntent(activity)).
 * Pour Signal, c'est Signal qui le demande pendant son inscription, ou Reglages > Applications >
 * Signal > Batterie > Non restreinte en mode maintenance.
 */
object BatteryOptimization {

    fun isIgnoring(context: Context): Boolean = isIgnoring(context, context.packageName)

    fun isIgnoring(context: Context, packageName: String): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(packageName) == true

    /** Tablette familiale dediee : l'exemption est justifiee (appels entrants en veille). */
    @SuppressLint("BatteryLife")
    fun requestIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
}
