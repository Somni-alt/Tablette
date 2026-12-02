package fr.tablette.appels.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import fr.tablette.appels.R
import fr.tablette.appels.kiosk.MainActivity

/**
 * Brings our screen to the front and owns the foreground-service notification.
 *
 * No ringtone of our own: Signal rings. Nothing here ever answers or declines a call.
 *
 * Bringing MainActivity to the front from the background needs the SYSTEM_ALERT_WINDOW app-op
 * (granted at provisioning: adb shell appops set fr.tablette.appels SYSTEM_ALERT_WINDOW allow):
 * the Device Owner role alone is not exempt from the background activity start limits.
 * MainActivity has turnScreenOn/showWhenLocked, so this also wakes the screen.
 */
class Ringer(context: Context) {

    private val app = context.applicationContext
    private val notifications = app.getSystemService(NotificationManager::class.java)

    init {
        createChannel()
    }

    private fun createChannel() {
        val service = NotificationChannel(
            CHANNEL_SERVICE,
            app.getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Surveillance des appels Signal"
            setShowBadge(false)
        }
        try {
            notifications?.createNotificationChannel(service)
            // Canal de sonnerie de la version Linphone : plus utilise.
            notifications?.deleteNotificationChannel(OLD_CHANNEL_CALLS)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot create the notification channel", e)
        }
    }

    /** Our screen in front (incoming call, end of call, Signal left in front). Safe to call any time. */
    fun bringAppToFront() {
        if (!canStartFromBackground()) {
            Log.w(TAG, "Overlay app-op missing: Android may refuse to bring the app to the front")
        }
        try {
            app.startActivity(
                Intent(app, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Cannot bring the app to the front", e)
        }
    }

    private fun canStartFromBackground(): Boolean = try {
        Settings.canDrawOverlays(app)
    } catch (e: Exception) {
        false
    }

    /** Low-importance notification for the foreground CallService. */
    fun serviceNotification(): Notification =
        Notification.Builder(app, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("Tablette d'appels")
            .setContentText("Prête à recevoir les appels")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openMainActivity())
            .build()

    private fun openMainActivity(): PendingIntent {
        val intent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            app,
            REQUEST_SERVICE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        private const val TAG = "Tablette/Ringer"

        const val CHANNEL_SERVICE = "service"
        const val ID_SERVICE = 1001

        private const val OLD_CHANNEL_CALLS = "calls"
        private const val REQUEST_SERVICE = 10
    }
}
