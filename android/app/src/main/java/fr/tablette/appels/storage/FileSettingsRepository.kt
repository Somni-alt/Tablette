package fr.tablette.appels.storage

import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.SettingsRepository
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings (call hours, pause, limits), stored in "settings.json".
 * Missing file (first run): default hours. Unreadable file: NO call hours at all (fail closed)
 * until a parent saves the hours again in admin mode.
 * Keys written by older versions (for example the Linphone-era "zrtpGateTimeoutSeconds") are ignored.
 */
class FileSettingsRepository(dir: File) : SettingsRepository {

    private val store = JsonFileStore(
        file = File(dir, FILE_NAME),
        serializer = Settings.serializer(),
        default = { Settings() },
        unreadable = { CLOSED_SETTINGS },
    )
    private val lock = Any()
    private val _settings = MutableStateFlow(store.load())

    override val settings: StateFlow<Settings> = _settings.asStateFlow()

    /**
     * Applies [transform] and saves the result.
     * @throws IllegalArgumentException if the new settings are out of range (nothing is saved).
     * @throws java.io.IOException if the file cannot be written (nothing is changed then).
     */
    override fun update(transform: (Settings) -> Settings) {
        synchronized(lock) {
            val current = _settings.value
            val next = transform(current)
            if (next == current) return
            validate(next)
            store.save(next)
            _settings.value = next
        }
    }

    private fun validate(s: Settings) {
        for ((day, windows) in s.callWindows) {
            require(day in 1..7) { "ISO day must be 1..7: $day" }
            for (w in windows) {
                require(w.startMinute in 0 until MINUTES_PER_DAY) { "startMinute out of range: ${w.startMinute}" }
                require(w.endMinute in 0..MINUTES_PER_DAY) { "endMinute out of range: ${w.endMinute}" }
            }
        }
        require(s.pauseUntilEpochMs >= 0) { "pauseUntilEpochMs must be >= 0" }
        require(s.maxCallMinutes >= 1) { "maxCallMinutes must be >= 1" }
        require(s.maxAttemptsPer10Min >= 1) { "maxAttemptsPer10Min must be >= 1" }
        require(s.ringTimeoutSeconds >= 1) { "ringTimeoutSeconds must be >= 1" }
    }

    companion object {
        private const val FILE_NAME = "settings.json"
        private const val MINUTES_PER_DAY = 24 * 60

        /** Used when settings.json is unreadable: nothing rings, the child cannot call. */
        val CLOSED_SETTINGS = Settings(callWindows = emptyMap())
    }
}
