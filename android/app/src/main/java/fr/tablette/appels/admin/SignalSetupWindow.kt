package fr.tablette.appels.admin

import android.content.Context
import android.util.Log

/**
 * Fenetre du mode inscription Signal (KioskController.enterSignalSetup).
 *
 * L'heure de fin est ecrite dans les preferences pour que RejectAllCallsService laisse passer
 * l'appel vocal de verification de Signal, meme si notre processus a redemarre entre-temps.
 * Fail closed : une fenetre expiree, illisible, ou plus longue que [DURATION_MS] (horloge
 * reculee) est consideree fermee.
 */
object SignalSetupWindow {

    /** Duree maximale du mode inscription Signal (retour automatique au kiosque ensuite). */
    const val DURATION_MS = 15 * 60_000L

    private const val TAG = "TabletteAdmin"
    private const val PREFS_NAME = "signal_setup"
    private const val KEY_UNTIL = "until_epoch_ms"

    /** Regle pure (testee) : la fenetre est-elle ouverte a l'instant [nowMs] ? */
    fun isOpen(untilMs: Long, nowMs: Long): Boolean =
        untilMs > nowMs && untilMs - nowMs <= DURATION_MS

    fun isOpen(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        isOpen(untilMs(context), nowMs)

    /** Heure de fin enregistree (epoch ms), ou 0 si aucune. */
    fun untilMs(context: Context): Long =
        try {
            prefs(context).getLong(KEY_UNTIL, 0L)
        } catch (e: Exception) {
            Log.w(TAG, "Fenetre d'inscription Signal illisible : consideree fermee", e)
            0L
        }

    fun open(context: Context, untilMs: Long) {
        prefs(context).edit().putLong(KEY_UNTIL, untilMs).apply()
    }

    /** commit() : la fermeture doit survivre a un arret brutal juste apres. */
    fun close(context: Context) {
        try {
            prefs(context).edit().remove(KEY_UNTIL).commit()
        } catch (e: Exception) {
            Log.e(TAG, "Impossible d'effacer la fenetre d'inscription Signal", e)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
