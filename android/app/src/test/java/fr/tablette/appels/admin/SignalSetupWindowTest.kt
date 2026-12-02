package fr.tablette.appels.admin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalSetupWindowTest {

    private val now = 1_800_000_000_000L
    private val duration = SignalSetupWindow.DURATION_MS

    @Test
    fun noWindow_isClosed() {
        assertFalse(SignalSetupWindow.isOpen(0L, now))
    }

    @Test
    fun freshWindow_isOpen() {
        assertTrue(SignalSetupWindow.isOpen(now + duration, now))
        assertTrue(SignalSetupWindow.isOpen(now + 1, now))
    }

    @Test
    fun expiredWindow_isClosed() {
        assertFalse(SignalSetupWindow.isOpen(now, now))
        assertFalse(SignalSetupWindow.isOpen(now - 1, now))
    }

    @Test
    fun windowLongerThanTheMaximum_isClosed() {
        // Horloge reculee ou valeur corrompue : fail closed.
        assertFalse(SignalSetupWindow.isOpen(now + duration + 1, now))
        assertFalse(SignalSetupWindow.isOpen(Long.MAX_VALUE, now))
    }

    @Test
    fun durationIsFifteenMinutes() {
        assertTrue(duration == 15 * 60_000L)
    }
}
