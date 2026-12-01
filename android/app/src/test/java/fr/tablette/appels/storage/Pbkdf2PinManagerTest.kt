package fr.tablette.appels.storage

import fr.tablette.appels.core.AdminSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Pbkdf2PinManagerTest {

    private class MemoryPinStore : PinStore {
        var state = PinState()
        override fun read(): PinState = state
        override fun write(state: PinState) {
            this.state = state
        }
    }

    private val store = MemoryPinStore()

    // Peu d'iterations pour garder des tests rapides ; un test verifie la valeur reelle.
    private val pins = Pbkdf2PinManager(store, iterations = 1_000)

    private val pinA = "123456"
    private val pinB = "98765432"
    private val t0 = 1_800_000_000_000L

    private fun failTimes(n: Int, now: Long) {
        repeat(n) { assertNull(pins.verify("000000", now)) }
    }

    // --- Codes valides -----------------------------------------------------

    @Test
    fun noPinInitially() {
        assertFalse(pins.hasAnyPin())
        assertNull(pins.verify(pinA, t0))
        assertEquals(0, store.state.failedAttempts)
    }

    @Test
    fun setAndVerify_returnsTheMatchingSlot() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        pins.setPin(AdminSlot.PARENT_B, pinB)
        assertTrue(pins.hasAnyPin())
        assertEquals(AdminSlot.PARENT_A, pins.verify(pinA, t0))
        assertEquals(AdminSlot.PARENT_B, pins.verify(pinB, t0))
    }

    @Test
    fun setPin_replacesThePreviousPin() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        pins.setPin(AdminSlot.PARENT_A, "55556666")
        assertNull(pins.verify(pinA, t0))
        assertEquals(AdminSlot.PARENT_A, pins.verify("55556666", t0))
    }

    @Test
    fun wrongPin_returnsNullAndCountsAFailure() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        assertNull(pins.verify("654321", t0))
        assertNull(pins.verify("1234567", t0))
        assertEquals(2, store.state.failedAttempts)
        assertEquals(0L, pins.lockoutRemainingMs(t0))
    }

    @Test
    fun malformedInputToVerify_isAFailure() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        assertNull(pins.verify("", t0))
        assertNull(pins.verify("12a456", t0))
        assertEquals(2, store.state.failedAttempts)
    }

    @Test
    fun pinIsNeverStoredInClear() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        val entry = store.state.slots.getValue(AdminSlot.PARENT_A)
        assertFalse(entry.hashB64.contains(pinA))
        assertFalse(entry.saltB64.contains(pinA))
        assertFalse(store.state.toString().contains(pinA))
    }

    @Test
    fun saltIsRandom() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        pins.setPin(AdminSlot.PARENT_B, pinA)
        val a = store.state.slots.getValue(AdminSlot.PARENT_A)
        val b = store.state.slots.getValue(AdminSlot.PARENT_B)
        assertNotEquals(a.saltB64, b.saltB64)
        assertNotEquals(a.hashB64, b.hashB64)
        assertEquals(16, java.util.Base64.getDecoder().decode(a.saltB64).size)
    }

    @Test
    fun defaultConstructor_uses120000Iterations() {
        val real = Pbkdf2PinManager(store)
        real.setPin(AdminSlot.PARENT_A, pinA)
        assertEquals(120_000, store.state.slots.getValue(AdminSlot.PARENT_A).iterations)
        assertEquals(AdminSlot.PARENT_A, real.verify(pinA, t0))
    }

    @Test
    fun storedIterationsAreUsedForVerification() {
        // Un code enregistre avec un autre nombre d'iterations reste valide.
        Pbkdf2PinManager(store, iterations = 2_000).setPin(AdminSlot.PARENT_B, pinB)
        assertEquals(AdminSlot.PARENT_B, pins.verify(pinB, t0))
    }

    // --- Format du code ----------------------------------------------------

    @Test
    fun pinLength_6To12DigitsAccepted() {
        pins.setPin(AdminSlot.PARENT_A, "123456")
        pins.setPin(AdminSlot.PARENT_B, "123456789012")
        assertEquals(AdminSlot.PARENT_B, pins.verify("123456789012", t0))
    }

    @Test
    fun invalidPins_areRejectedBySetPin() {
        val invalid = listOf(
            "", "12345", "1234567890123", "12345a", "123 456", " 123456", "123456\n",
            "١٢٣٤٥٦", // chiffres arabes-indiens : pas des chiffres ASCII
            "+123456", "-123456",
        )
        for (pin in invalid) {
            try {
                pins.setPin(AdminSlot.PARENT_A, pin)
                fail("PIN should be rejected: '$pin'")
            } catch (expected: IllegalArgumentException) {
                // ok
            }
        }
        assertFalse(pins.hasAnyPin())
    }

    // --- Delai croissant ---------------------------------------------------

    @Test
    fun backoff_startsAfterThreeFailures() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(2, t0)
        assertEquals(0L, pins.lockoutRemainingMs(t0))
        failTimes(1, t0)
        assertEquals(30_000L, pins.lockoutRemainingMs(t0))
        assertEquals(10_000L, pins.lockoutRemainingMs(t0 + 20_000L))
        assertEquals(0L, pins.lockoutRemainingMs(t0 + 30_000L))
    }

    @Test
    fun lockout_blocksEvenTheRightPin() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(3, t0)
        assertNull(pins.verify(pinA, t0 + 1_000L))
        assertNull(pins.verify(pinA, t0 + 29_999L))
        assertEquals(AdminSlot.PARENT_A, pins.verify(pinA, t0 + 30_000L))
    }

    @Test
    fun attemptsWhileLocked_areNotCounted() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(3, t0)
        repeat(10) { assertNull(pins.verify("000000", t0 + 1_000L)) }
        assertEquals(3, store.state.failedAttempts)
        assertEquals(29_000L, pins.lockoutRemainingMs(t0 + 1_000L))
    }

    @Test
    fun backoff_doublesOnEachFurtherFailure() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        var now = t0
        failTimes(3, now)
        val expected = listOf(60_000L, 120_000L, 240_000L, 480_000L)
        for (delay in expected) {
            now += pins.lockoutRemainingMs(now) // attendre la fin du blocage
            assertNull(pins.verify("000000", now))
            assertEquals(delay, pins.lockoutRemainingMs(now))
        }
    }

    @Test
    fun backoff_isCappedAtOneHour() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        var now = t0
        repeat(30) {
            now += pins.lockoutRemainingMs(now)
            assertNull(pins.verify("000000", now))
            assertTrue(pins.lockoutRemainingMs(now) <= 3_600_000L)
        }
        assertEquals(3_600_000L, pins.lockoutRemainingMs(now))
    }

    @Test
    fun lockoutDurations_matchThePolicy() {
        assertEquals(0L, Pbkdf2PinManager.lockoutDurationMs(0))
        assertEquals(0L, Pbkdf2PinManager.lockoutDurationMs(2))
        assertEquals(30_000L, Pbkdf2PinManager.lockoutDurationMs(3))
        assertEquals(60_000L, Pbkdf2PinManager.lockoutDurationMs(4))
        assertEquals(1_920_000L, Pbkdf2PinManager.lockoutDurationMs(9))
        assertEquals(3_600_000L, Pbkdf2PinManager.lockoutDurationMs(10))
        assertEquals(3_600_000L, Pbkdf2PinManager.lockoutDurationMs(Int.MAX_VALUE))
    }

    @Test
    fun success_resetsTheCounter() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(2, t0)
        assertEquals(AdminSlot.PARENT_A, pins.verify(pinA, t0))
        assertEquals(0, store.state.failedAttempts)
        // Deux nouveaux echecs ne bloquent pas : le compteur est reparti de zero.
        failTimes(2, t0)
        assertEquals(0L, pins.lockoutRemainingMs(t0))
    }

    @Test
    fun success_afterLockoutResetsTheBackoff() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(5, t0) // 3e echec bloque ; les 4e et 5e tombent pendant le blocage
        assertEquals(AdminSlot.PARENT_A, pins.verify(pinA, t0 + 30_000L))
        assertEquals(0, store.state.failedAttempts)
        assertEquals(0L, store.state.lockedUntilEpochMs)
        failTimes(1, t0 + 30_000L)
        assertEquals(0L, pins.lockoutRemainingMs(t0 + 30_000L))
    }

    @Test
    fun failuresAreSharedBetweenSlots() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        pins.setPin(AdminSlot.PARENT_B, pinB)
        failTimes(3, t0)
        assertNull(pins.verify(pinB, t0 + 1_000L))
    }

    @Test
    fun lockoutSurvivesARestart() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(3, t0)
        val afterRestart = Pbkdf2PinManager(store, iterations = 1_000)
        assertNull(afterRestart.verify(pinA, t0 + 1_000L))
        assertEquals(29_000L, afterRestart.lockoutRemainingMs(t0 + 1_000L))
    }

    @Test
    fun clockGoingBackwards_doesNotExtendTheLockout() {
        pins.setPin(AdminSlot.PARENT_A, pinA)
        failTimes(3, t0)
        val tenDaysEarlier = t0 - 10L * 24 * 3_600_000L
        assertEquals(30_000L, pins.lockoutRemainingMs(tenDaysEarlier))
        assertEquals(AdminSlot.PARENT_A, pins.verify(pinA, tenDaysEarlier + 30_000L))
    }
}
