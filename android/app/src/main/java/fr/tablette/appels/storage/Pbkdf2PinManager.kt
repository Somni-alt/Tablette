package fr.tablette.appels.storage

import android.util.Log
import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.PinManager
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.serialization.Serializable

/** One parent's PIN, hashed with PBKDF2. Never the PIN itself. */
@Serializable
data class PinHash(
    val saltB64: String,
    val hashB64: String,
    val iterations: Int,
)

/** Everything the PIN manager persists: hashes per slot and the shared failure counter. */
@Serializable
data class PinState(
    val slots: Map<AdminSlot, PinHash> = emptyMap(),
    /** Consecutive failures since the last success. */
    val failedAttempts: Int = 0,
    /** No attempt is checked before this instant (epoch ms). 0 = not locked. */
    val lockedUntilEpochMs: Long = 0L,
)

interface PinStore {
    /** @throws IOException if the stored state exists but cannot be read (never "no PIN" then). */
    fun read(): PinState
    fun write(state: PinState)
}

/**
 * Stores the PIN state in "pins.json" (app-private storage).
 * Kept in memory after the first read: the PIN screen polls the lockout often.
 *
 * Fails closed: an unreadable pins.json (corrupt, or a future schema change), a "pins.json.bad"
 * copy left by an earlier failure, or a missing pins.json once a PIN was created (marker file)
 * makes [read] throw instead of returning "no PIN". Otherwise anyone who knows the hidden gesture
 * would get the first-run screen and create a new parent code. Recovery: ADB or re-provisioning.
 */
class FilePinStore(dir: File) : PinStore {
    private val file = File(dir, FILE_NAME)
    private val marker = File(dir, MARKER_NAME)
    private val store = JsonFileStore(
        file = file,
        serializer = PinState.serializer(),
        default = { PinState() },
        unreadable = { throw IOException("$FILE_NAME is unreadable") },
    )

    @Volatile
    private var cached: PinState? = null

    @Synchronized
    override fun read(): PinState {
        cached?.let { return it }
        if (!file.exists() && marker.exists()) throw IOException("$FILE_NAME is missing although a PIN was created")
        return store.load().also { cached = it }
    }

    @Synchronized
    override fun write(state: PinState) {
        store.save(state) // en cas d'echec d'ecriture, le cache garde l'ancien etat
        cached = state
        if (state.slots.isNotEmpty() && !marker.exists()) {
            try {
                marker.createNewFile()
            } catch (e: IOException) {
                Log.w(TAG, "Cannot create the PIN marker file (${e.javaClass.simpleName})")
            }
        }
    }

    private companion object {
        const val TAG = "FilePinStore"
        const val FILE_NAME = "pins.json"
        const val MARKER_NAME = "pins.provisioned"
    }
}

/**
 * Parent PINs (one per [AdminSlot]), hashed with PBKDF2WithHmacSHA256.
 *
 * - PIN: 6 to 12 ASCII digits.
 * - 16-byte random salt per PIN, 120 000 iterations, constant-time comparison.
 * - Backoff shared by both slots: after 3 consecutive failures, locked for 30 s, then
 *   the delay doubles on each further failure, up to 1 h. A success resets everything.
 *   The counter is persisted, so restarting the app does not reset it.
 * - While locked, [verify] returns null without checking the PIN or counting a failure.
 *
 * Hashing is slow on purpose (about a second on a small tablet): call [verify] and
 * [setPin] off the main thread.
 */
class Pbkdf2PinManager internal constructor(
    private val store: PinStore,
    private val iterations: Int,
) : PinManager {

    constructor(store: PinStore) : this(store, DEFAULT_ITERATIONS)

    init {
        require(iterations >= 1) { "iterations must be >= 1" }
    }

    private val random = SecureRandom()
    private val lock = Any()

    /** Fails closed: if the stored state cannot be read, a PIN is assumed to exist (no first-run screen). */
    override fun hasAnyPin(): Boolean = synchronized(lock) {
        readOrNull()?.slots?.isNotEmpty() ?: true
    }

    /** True if [slot] has a PIN. Fails closed like [hasAnyPin]. */
    fun hasPin(slot: AdminSlot): Boolean = synchronized(lock) {
        readOrNull()?.slots?.containsKey(slot) ?: true
    }

    private fun readOrNull(): PinState? =
        try {
            store.read()
        } catch (e: Exception) {
            null
        }

    /**
     * Sets or replaces the PIN of [slot].
     * Does not refuse a PIN equal to the other parent's one: refusing would reveal it.
     * @throws IllegalArgumentException if the PIN is not 6 to 12 digits.
     */
    override fun setPin(slot: AdminSlot, pin: String) {
        require(isValidPin(pin)) { "PIN must be 6 to 12 digits" }
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val hash = pbkdf2(pin, salt, iterations)
        val entry = PinHash(b64(salt), b64(hash), iterations)
        synchronized(lock) {
            val state = store.read()
            store.write(state.copy(slots = state.slots + (slot to entry)))
        }
    }

    override fun verify(pin: String, nowMs: Long): AdminSlot? = synchronized(lock) {
        // Etat illisible : aucun code n'est accepte (recuperation par ADB ou reprovisionnement).
        val stored = readOrNull() ?: return null
        val state = clampLockout(stored, nowMs)
        if (state.lockedUntilEpochMs > nowMs) return null
        if (state.slots.isEmpty()) return null

        var match: AdminSlot? = null
        if (isValidPin(pin)) {
            // On calcule toujours tous les emplacements : la duree ne revele pas lequel correspond.
            for (slot in AdminSlot.entries) {
                val entry = state.slots[slot] ?: continue
                if (matches(pin, entry) && match == null) match = slot
            }
        }

        if (match != null) {
            if (state.failedAttempts != 0 || state.lockedUntilEpochMs != 0L) {
                store.write(state.copy(failedAttempts = 0, lockedUntilEpochMs = 0L))
            }
            return match
        }
        val failures = state.failedAttempts + 1
        val delay = lockoutDurationMs(failures)
        store.write(
            state.copy(
                failedAttempts = failures,
                lockedUntilEpochMs = if (delay > 0) nowMs + delay else 0L,
            )
        )
        null
    }

    override fun lockoutRemainingMs(nowMs: Long): Long = synchronized(lock) {
        val stored = readOrNull() ?: return 0L
        val state = clampLockout(stored, nowMs)
        (state.lockedUntilEpochMs - nowMs).coerceAtLeast(0L)
    }

    /**
     * If the clock went backwards, lockedUntil can be far in the future: cap the remaining
     * time to the delay that matches the failure count, so a parent is never locked out
     * for longer than intended.
     */
    private fun clampLockout(state: PinState, nowMs: Long): PinState {
        val maxDelay = lockoutDurationMs(state.failedAttempts)
        if (state.lockedUntilEpochMs - nowMs <= maxDelay) return state
        val fixed = state.copy(lockedUntilEpochMs = if (maxDelay > 0) nowMs + maxDelay else 0L)
        store.write(fixed)
        return fixed
    }

    private fun matches(pin: String, entry: PinHash): Boolean {
        val salt = unb64(entry.saltB64) ?: return false
        val expected = unb64(entry.hashB64) ?: return false
        if (entry.iterations < 1) return false
        val actual = pbkdf2(pin, salt, entry.iterations)
        return constantTimeEquals(actual, expected)
    }

    companion object {
        const val DEFAULT_ITERATIONS = 120_000
        const val SALT_BYTES = 16
        const val HASH_BITS = 256
        const val MIN_LENGTH = 6
        const val MAX_LENGTH = 12
        const val FREE_ATTEMPTS = 3
        const val FIRST_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 60 * 60_000L

        private val PIN_FORMAT = Regex("^[0-9]{$MIN_LENGTH,$MAX_LENGTH}$")

        fun isValidPin(pin: String): Boolean = PIN_FORMAT.matches(pin)

        /** 0 for the first 2 failures, then 30 s, 60 s, 120 s ... capped at 1 h. */
        fun lockoutDurationMs(consecutiveFailures: Int): Long {
            if (consecutiveFailures < FREE_ATTEMPTS) return 0L
            val doublings = (consecutiveFailures - FREE_ATTEMPTS).coerceAtMost(20)
            return (FIRST_LOCKOUT_MS shl doublings).coerceAtMost(MAX_LOCKOUT_MS)
        }

        private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
            val chars = pin.toCharArray()
            val spec = PBEKeySpec(chars, salt, iterations, HASH_BITS)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
                chars.fill('\u0000')
            }
        }

        private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
            var diff = a.size xor b.size
            for (i in 0 until minOf(a.size, b.size)) diff = diff or (a[i].toInt() xor b[i].toInt())
            return diff == 0
        }

        private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

        private fun unb64(s: String): ByteArray? =
            try { Base64.getDecoder().decode(s) } catch (e: IllegalArgumentException) { null }
    }
}
