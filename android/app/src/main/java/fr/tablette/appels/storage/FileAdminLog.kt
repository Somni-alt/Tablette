package fr.tablette.appels.storage

import android.util.Log
import fr.tablette.appels.core.AdminLog
import fr.tablette.appels.core.AdminLogEntry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Append-only administration log, one JSON object per line in "admin_log.jsonl".
 *
 * Existing lines are never rewritten, reordered or truncated: [append] only adds bytes
 * at the end of the file. JSON escapes newlines inside strings, so one entry is always
 * exactly one line.
 */
class FileAdminLog(
    dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) : AdminLog {

    private val file = File(dir, FILE_NAME)
    private val lock = Any()

    /** @throws IOException if the line cannot be written. */
    override fun append(actor: String, action: String, details: String) {
        val entry = AdminLogEntry(atEpochMs = clock(), actor = actor, action = action, details = details)
        val line = storageJson.encodeToString(AdminLogEntry.serializer(), entry) + "\n"
        synchronized(lock) {
            file.absoluteFile.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Cannot create log directory") }
            // Apres un arret brutal, la derniere ligne peut etre incomplete : on la termine
            // pour que la nouvelle entree reste lisible (on ajoute, on ne reecrit rien).
            val prefix = if (endsWithoutNewline()) "\n" else ""
            FileOutputStream(file, /* append = */ true).use { out ->
                out.write((prefix + line).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        }
    }

    /** All readable entries, in file order (oldest first). Malformed lines are skipped. */
    override fun entries(): List<AdminLogEntry> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        var skipped = 0
        val result = ArrayList<AdminLogEntry>()
        file.forEachLine(Charsets.UTF_8) { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachLine
            try {
                result += storageJson.decodeFromString(AdminLogEntry.serializer(), line)
            } catch (e: Exception) {
                skipped++
            }
        }
        if (skipped > 0) Log.w(TAG, "Skipped $skipped malformed admin log line(s)")
        result
    }

    private fun endsWithoutNewline(): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(raf.length() - 1)
            return raf.read() != '\n'.code
        }
    }

    private companion object {
        const val TAG = "FileAdminLog"
        const val FILE_NAME = "admin_log.jsonl"
    }
}
