package fr.tablette.appels.call

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.Log
import fr.tablette.appels.core.PhoneNumbers
import fr.tablette.appels.core.SIGNAL_PACKAGE

/**
 * Starts a Signal VIDEO call, the way the Android Contacts app does.
 *
 * For every discovered Signal user, Signal writes a contacts data row with the mime type
 * [VIDEO_CALL_MIME] (DATA1 = E.164 number). Its exported activity webrtc.VoiceCallShare
 * (protected by CALL_PHONE) handles ACTION_VIEW on content://com.android.contacts/data/<row id>
 * with that type and starts the video call at once.
 *
 * Called only from the child's tap on the green button (through the engine). Never logs numbers.
 */
class SignalLauncher(context: Context) {

    enum class Result { OK, SIGNAL_MISSING, ROW_MISSING, NO_PERMISSION, FAILED }

    private val app = context.applicationContext

    fun isSignalInstalled(): Boolean = try {
        val info = app.packageManager.getApplicationInfo(SIGNAL_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        info.enabled
    } catch (e: PackageManager.NameNotFoundException) {
        false
    } catch (e: Exception) {
        false
    }

    /**
     * Id of Signal's video-call data row for [phoneNumber] (numbers compared after
     * PhoneNumbers.normalize on both sides), or null. Throws SecurityException without READ_CONTACTS.
     */
    fun findVideoCallRowId(phoneNumber: String): Long? {
        val target = PhoneNumbers.normalize(phoneNumber) ?: return null
        app.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID, ContactsContract.Data.DATA1),
            "${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(VIDEO_CALL_MIME),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (PhoneNumbers.normalize(c.getString(1)) == target) return c.getLong(0)
            }
        }
        return null
    }

    fun launch(phoneNumber: String): Result {
        if (!isSignalInstalled()) return Result.SIGNAL_MISSING
        if (!granted(Manifest.permission.CALL_PHONE) || !granted(Manifest.permission.READ_CONTACTS)) {
            return Result.NO_PERMISSION
        }
        val rowId = try {
            findVideoCallRowId(phoneNumber)
        } catch (e: SecurityException) {
            return Result.NO_PERMISSION
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read the contacts", e)
            return Result.FAILED
        } ?: return Result.ROW_MISSING

        val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, rowId)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, VIDEO_CALL_MIME)
            .setPackage(SIGNAL_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            app.startActivity(intent)
            Result.OK
        } catch (e: ActivityNotFoundException) {
            Result.SIGNAL_MISSING
        } catch (e: SecurityException) {
            Result.NO_PERMISSION
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start the Signal call", e)
            Result.FAILED
        }
    }

    private fun granted(permission: String): Boolean =
        app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "Tablette/SignalLaunch"
        const val VIDEO_CALL_MIME = "vnd.android.cursor.item/vnd.org.thoughtcrime.securesms.videocall"

        /** Readable French message for the admin status screen, or null for OK. */
        fun message(result: Result): String? = when (result) {
            Result.OK -> null
            Result.SIGNAL_MISSING -> "Signal n'est pas installé ou est désactivé"
            Result.ROW_MISSING -> "Signal ne connaît pas encore ce contact (ligne « appel vidéo » absente)"
            Result.NO_PERMISSION -> "Permission manquante : appels téléphoniques ou contacts"
            Result.FAILED -> "Impossible de lancer l'appel Signal"
        }
    }
}
