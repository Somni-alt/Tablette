package fr.tablette.appels.storage

import android.util.Log
import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallLogRepository
import java.io.File

/**
 * Short call history (who, when, how long), stored in "call_log.json".
 * Newest first, capped at [MAX_ENTRIES]: older entries are dropped for good.
 *
 * Only the contact id is kept, never a phone number. Entries written by the Linphone version are
 * tolerated: their "sipAddress" field is ignored (and disappears at the next write), entries with
 * an outcome that no longer exists are dropped (only their count is logged).
 */
class FileCallLogRepository(dir: File) : CallLogRepository {

    private val store = JsonFileStore(
        file = File(dir, FILE_NAME),
        serializer = TolerantListSerializer(CallLogEntry.serializer()) { n ->
            Log.w(TAG, "Dropped $n unreadable call log entr(ies) (old format)")
        },
    ) { emptyList() }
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
        private const val TAG = "FileCallLogRepository"
        private const val FILE_NAME = "call_log.json"
    }
}
