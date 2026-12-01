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
 * - [load] returns [default] when the file is missing (first run).
 * - [load] returns [unreadable] when the file cannot be decoded (a corrupt file is kept aside as
 *   "<name>.bad" so that it can be inspected, never silently destroyed), and also later when the
 *   file is missing but "<name>.bad" exists. [unreadable] defaults to [default]; a store that must
 *   fail closed (PINs, call hours) gives a stricter value, or throws.
 * - [save] is atomic: write to a temporary file, fsync, then rename over the target.
 *   A crash during save leaves either the old file or the new one, never half of one.
 *
 * Never logs file contents (they can hold SIP addresses or the account password).
 */
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    unreadable: (() -> T)? = null,
    private val default: () -> T,
) {
    private val unreadable: () -> T = unreadable ?: default
    private val lock = Any()

    private val badFile: File get() = File(file.absoluteFile.parentFile, file.name + ".bad")

    fun load(): T = synchronized(lock) {
        if (!file.exists()) {
            // Fichier illisible mis de cote lors d'un demarrage precedent : pas un premier demarrage.
            return if (badFile.exists()) unreadable() else default()
        }
        val decoded = try {
            storageJson.decodeFromString(serializer, file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            // Ne jamais journaliser le contenu : seulement le nom du fichier et le type d'erreur.
            Log.e(TAG, "Unreadable ${file.name} (${e.javaClass.simpleName}), using the fallback value")
            keepCorruptCopy()
            return unreadable()
        }
        decoded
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
            Files.move(file.toPath(), badFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot move aside corrupt ${file.name} (${e.javaClass.simpleName})")
        }
    }

    private companion object {
        const val TAG = "JsonFileStore"
    }
}
