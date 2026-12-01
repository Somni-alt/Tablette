package fr.tablette.appels.storage

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** Format JSON commun a tous les fichiers de stockage. */
internal val storageJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Stores one value of type [T] in a JSON file, in app-private storage.
 *
 * - [load] returns [default] when the file is missing or unreadable (a corrupt file is
 *   kept aside as "<name>.bad" so that it can be inspected, never silently destroyed).
 * - [save] is atomic: write to a temporary file, fsync, then rename over the target.
 *   A crash during save leaves either the old file or the new one, never half of one.
 *
 * Never logs file contents (they can hold SIP addresses or the account password).
 */
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
) {
    private val lock = Any()

    fun load(): T = synchronized(lock) {
        if (!file.exists()) return default()
        try {
            storageJson.decodeFromString(serializer, file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            // Ne jamais journaliser le contenu : seulement le nom du fichier et le type d'erreur.
            Log.e(TAG, "Unreadable ${file.name} (${e.javaClass.simpleName}), using defaults")
            keepCorruptCopy()
            default()
        }
    }

    /** Writes [value] atomically. Throws [IOException] if the disk write fails. */
    fun save(value: T): Unit = synchronized(lock) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("No parent directory for ${file.name}")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
        val bytes = storageJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
        val tmp = File(dir, file.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            moveOver(tmp, file)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    private fun moveOver(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun keepCorruptCopy() {
        try {
            val bad = File(file.absoluteFile.parentFile, file.name + ".bad")
            Files.move(file.toPath(), bad.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot move aside corrupt ${file.name} (${e.javaClass.simpleName})")
        }
    }

    private companion object {
        const val TAG = "JsonFileStore"
    }
}
