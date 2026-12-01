package fr.tablette.appels.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.provider.Settings
import android.util.Log
import fr.tablette.appels.R
import fr.tablette.appels.core.Contact
import fr.tablette.appels.kiosk.MainActivity
import kotlin.math.ceil

/**
 * Incoming-call notification (full screen, CallStyle) and ringtone.
 *
 * Rule: nothing here ever answers or declines a call. Every PendingIntent only opens
 * MainActivity; the child must tap the big green button inside the app.
 */
class Ringer(context: Context) {

    private val app = context.applicationContext
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private var ringtone: Ringtone? = null

    init {
        createChannels()
    }

    private fun createChannels() {
        val callsName = app.getString(R.string.call_channel_name)
        val calls = NotificationChannel(CHANNEL_CALLS, callsName, NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Appels entrants"
            // Le son est joue par startRingtone(), pas par la notification.
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val serviceName = app.getString(R.string.service_channel_name)
        val service = NotificationChannel(CHANNEL_SERVICE, serviceName, NotificationManager.IMPORTANCE_MIN).apply {
            description = "Connexion permanente au service d'appel"
            setShowBadge(false)
        }
        try {
            notifications?.createNotificationChannels(listOf(calls, service))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot create notification channels", e)
        }
    }

    /**
     * Brings the kiosk to the front (it turns the screen on: android:turnScreenOn), shows the
     * full-screen incoming-call notification as a backup, then starts the ringtone loop.
     */
    fun startIncoming(contact: Contact) {
        bringKioskToFront()
        showIncomingNotification(contact)
        startRingtone()
    }

    /**
     * Screen off = MainActivity stopped, and SystemUI may suppress the full-screen intent in lock task
     * mode. A Device Owner app is exempt from the background activity start limits: relaunching the
     * activity directly resumes it, which turns the screen on. Nothing is answered here.
     */
    private fun bringKioskToFront() {
        try {
            app.startActivity(
                Intent(app, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Cannot bring the kiosk to the front", e)
        }
    }

    /** Stops the ringtone and removes the incoming-call notification. Safe to call any time. */
    fun stop() {
        stopRingtone()
        try {
            notifications?.cancel(ID_INCOMING)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot cancel incoming notification", e)
        }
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
            .setContentIntent(openMainActivity(REQUEST_SERVICE))
            .build()

    private fun showIncomingNotification(contact: Contact) {
        val caller = Person.Builder()
            .setName(contact.displayName)
            .setImportant(true)
            .build()
        // Les deux boutons de la notification ouvrent seulement l'application.
        val style = Notification.CallStyle.forIncomingCall(
            caller,
            openMainActivity(REQUEST_DECLINE),
            openMainActivity(REQUEST_ANSWER),
        )
        val fullScreen = openMainActivity(REQUEST_FULL_SCREEN)
        val notification = Notification.Builder(app, CHANNEL_CALLS)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(contact.label)
            .setContentText("${contact.displayName} t'appelle !")
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreen)
            .setFullScreenIntent(fullScreen, true)
            .setStyle(style)
            .build()
        try {
            notifications?.notify(ID_INCOMING, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS non accorde (hors gestionnaire d'appareil) : l'ecran du kiosque sonne quand meme.
            Log.w(TAG, "Cannot post incoming notification", e)
        }
    }

    private fun openMainActivity(requestCode: Int): PendingIntent {
        val intent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            app,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun startRingtone() {
        stopRingtone()
        ensureAudibleRinger()
        val uri = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_RINGTONE_URI
        val tone = try {
            RingtoneManager.getRingtone(app, uri)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot load ringtone", e)
            null
        } ?: return
        try {
            tone.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            tone.setLooping(true)
            tone.play()
            ringtone = tone
        } catch (e: Exception) {
            Log.w(TAG, "Cannot play ringtone", e)
        }
    }

    private fun stopRingtone() {
        try {
            ringtone?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot stop ringtone", e)
        }
        ringtone = null
    }

    /** Ringer mode normal and STREAM_RING at least 60 % of its maximum. */
    private fun ensureAudibleRinger() {
        val am = audio ?: return
        try {
            if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) am.ringerMode = AudioManager.RINGER_MODE_NORMAL
        } catch (e: SecurityException) {
            // Mode Ne pas deranger actif sans acces a sa politique : on ne force pas.
            Log.w(TAG, "Cannot change ringer mode", e)
        }
        try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_RING)
            val min = ceil(max * MIN_RING_VOLUME_RATIO).toInt()
            if (am.getStreamVolume(AudioManager.STREAM_RING) < min) {
                am.setStreamVolume(AudioManager.STREAM_RING, min, 0)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot raise ring volume", e)
        }
    }

    companion object {
        private const val TAG = "Tablette/Ringer"

        const val CHANNEL_CALLS = "calls"
        const val CHANNEL_SERVICE = "service"
        const val ID_SERVICE = 1001
        const val ID_INCOMING = 1002

        private const val REQUEST_SERVICE = 10
        private const val REQUEST_FULL_SCREEN = 11
        private const val REQUEST_ANSWER = 12
        private const val REQUEST_DECLINE = 13

        private const val MIN_RING_VOLUME_RATIO = 0.6
    }
}
