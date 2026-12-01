package fr.tablette.appels.storage

import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallLogRepository
import java.io.File
import kotlinx.serialization.builtins.ListSerializer

/**
 * Short call history (who, when, how long), stored in "call_log.json".
 * Newest first, capped at [MAX_ENTRIES]: older entries are dropped for good.
 */
class FileCallLogRepository(dir: File) : CallLogRepository {

    private val store = JsonFileStore(File(dir, FILE_NAME), ListSerializer(CallLogEntry.serializer())) { emptyList() }
    private val lock = Any()
    private var entries: List<CallLogEntry> = newestFirst(store.load())

    override fun append(entry: CallLogEntry) {
        synchronized(lock) {
            val next = newestFirst(listOf(entry) + entries)
            store.save(next)
            entries = next
        }
    }

    override fun recent(limit: Int): List<CallLogEntry> = synchronized(lock) {
        entries.take(limit.coerceAtLeast(0))
    }

    private fun newestFirst(list: List<CallLogEntry>): List<CallLogEntry> =
        list.sortedByDescending { it.atEpochMs }.take(MAX_ENTRIES)

    companion object {
        const val MAX_ENTRIES = 200
        private const val FILE_NAME = "call_log.json"
    }
}
