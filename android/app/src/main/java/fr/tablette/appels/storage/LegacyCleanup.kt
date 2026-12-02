package fr.tablette.appels.storage

import android.util.Log
import java.io.File

/**
 * Removes the storage files left by the Linphone version of the app.
 * "sip_account.json" held the SIP password in clear text and "linphonerc" may hold SIP credentials:
 * they must not stay on the tablet. "zrtp-secrets.db" is Linphone's ZRTP cache, now useless.
 * Call once at start-up with the same directory as the repositories (Context.filesDir).
 */
object LegacyCleanup {
    private const val TAG = "LegacyCleanup"

    private val OBSOLETE_FILES = listOf("sip_account.json", "sip_account.json.tmp", "sip_account.json.bad") +
        listOf("linphonerc", "linphonerc.tmp") +
        listOf("", "-journal", "-wal", "-shm").map { "zrtp-secrets.db$it" }

    /** Deletes the obsolete files in [dir] and returns how many were deleted. Never throws. */
    fun deleteObsoleteFiles(dir: File): Int {
        var deleted = 0
        for (name in OBSOLETE_FILES) {
            try {
                val f = File(dir, name)
                if (f.isFile && f.delete()) deleted++
                else if (f.exists()) Log.w(TAG, "Cannot delete an obsolete file")
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot delete an obsolete file (${e.javaClass.simpleName})")
            }
        }
        if (deleted > 0) Log.i(TAG, "Deleted $deleted obsolete file(s)")
        return deleted
    }
}
