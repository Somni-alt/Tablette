package fr.tablette.appels.call

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.SIGNAL_PACKAGE

/**
 * Watches Signal's notifications (and only Signal's: other packages are ignored, never read).
 *
 * - Call notifications (and ongoing ones) go to SignalCallEngine, which decides.
 * - Any other Signal notification (messages, missed calls) is cancelled at once, without reading
 *   its title or text.
 *
 * Notification access cannot be granted by the Device Owner API: a parent grants it once with
 *   adb shell cmd notification allow_listener fr.tablette.appels/fr.tablette.appels.call.SignalNotificationListener
 * (or from Settings in maintenance mode). SignalStatus.notificationAccess shows it.
 *
 * Callbacks run on the main thread.
 */
class SignalNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        current = this
        Log.i(TAG, "Notification listener connected")
        val signal = signalNotifications()
        val kept = signal.filter { keepOrCancel(it) }
        engine()?.onListenerConnected(kept)
    }

    override fun onListenerDisconnected() {
        if (current === this) current = null
        Log.w(TAG, "Notification listener disconnected")
        engine()?.onListenerDisconnected()
        try {
            requestRebind(ComponentName(this, SignalNotificationListener::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot request a rebind", e)
        }
    }

    override fun onDestroy() {
        if (current === this) {
            // Detruit sans onListenerDisconnected : le moteur doit le savoir (appel en cours arrete).
            current = null
            engine()?.onListenerDisconnected()
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != SIGNAL_PACKAGE) return
        if (keepOrCancel(sbn)) engine()?.onSignalNotificationPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != SIGNAL_PACKAGE) return
        engine()?.onSignalNotificationRemoved(sbn.key)
    }

    /** Signal's notifications currently posted (empty if the listener is not connected). */
    fun signalNotifications(): List<StatusBarNotification> = try {
        activeNotifications.orEmpty().filter { it.packageName == SIGNAL_PACKAGE }
    } catch (e: Exception) {
        // SecurityException si l'acces vient d'etre retire.
        emptyList()
    }

    /** True for a call (or ongoing) notification. Anything else is cancelled, unread. */
    private fun keepOrCancel(sbn: StatusBarNotification): Boolean {
        if (SignalNotificationAdapter.mustKeep(sbn)) return true
        if (sbn.isClearable) {
            try {
                cancelNotification(sbn.key)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot cancel a Signal notification", e)
            }
        }
        return false
    }

    private fun engine(): SignalCallEngine? = try {
        if (AppGraph.isInitialized) AppGraph.callEngine as? SignalCallEngine else null
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "Tablette/SignalListener"

        /** The connected listener, if any (main thread). Used by the engine to resync at start. */
        @Volatile
        var current: SignalNotificationListener? = null
            private set
    }
}
