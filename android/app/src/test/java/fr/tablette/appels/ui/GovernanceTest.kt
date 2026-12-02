package fr.tablette.appels.ui

import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.TextMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Constat 8 (securite 3.10, T14). */
class GovernanceTest {

    private val papa = Contact(
        id = "p",
        displayName = "Papa",
        label = "PAPA",
        phoneNumber = "+33612345678",
        canCallChild = false,
        childCanCall = false,
    )

    private fun everyDay(start: Int, end: Int) = Settings(callWindows = (1..7).associateWith { listOf(DailyWindow(start, end)) })

    @Test
    fun otherSlot() {
        assertEquals(AdminSlot.PARENT_B, Governance.otherSlot(AdminSlot.PARENT_A))
        assertEquals(AdminSlot.PARENT_A, Governance.otherSlot(AdminSlot.PARENT_B))
    }

    @Test
    fun pins_ownPinOrFirstCreationOnly() {
        assertTrue(Governance.maySetPin(AdminSlot.PARENT_A, AdminSlot.PARENT_A, targetHasPin = true))
        assertTrue(Governance.maySetPin(AdminSlot.PARENT_B, AdminSlot.PARENT_B, targetHasPin = true))
        assertTrue(Governance.maySetPin(AdminSlot.PARENT_A, AdminSlot.PARENT_B, targetHasPin = false))
        assertFalse(Governance.maySetPin(AdminSlot.PARENT_A, AdminSlot.PARENT_B, targetHasPin = true))
        assertFalse(Governance.maySetPin(AdminSlot.PARENT_B, AdminSlot.PARENT_A, targetHasPin = true))
    }

    @Test
    fun contact_newNumberNameOrRightOn_isWidening() {
        assertTrue(Governance.isWideningContactChange(null, papa))
        assertTrue(Governance.isWideningContactChange(papa, papa.copy(phoneNumber = "+33698765432")))
        // Le nom sert a reconnaitre l'appelant quand Signal ne donne pas le numero.
        assertTrue(Governance.isWideningContactChange(papa, papa.copy(displayName = "Papou")))
        assertTrue(Governance.isWideningContactChange(papa, papa.copy(canCallChild = true)))
        assertTrue(Governance.isWideningContactChange(papa, papa.copy(childCanCall = true)))
    }

    @Test
    fun contact_restrictingOrCosmetic_isNotWidening() {
        val full = papa.copy(canCallChild = true, childCanCall = true)
        assertFalse(Governance.isWideningContactChange(full, full.copy(canCallChild = false)))
        assertFalse(Governance.isWideningContactChange(full, full.copy(childCanCall = false)))
        assertFalse(Governance.isWideningContactChange(full, full.copy(label = "PAPOU", position = 3)))
        // Meme nom a la casse et aux espaces pres (meme regle que findByDisplayName).
        assertFalse(Governance.isWideningContactChange(full, full.copy(displayName = "  papa ")))
        assertFalse(Governance.isWideningContactChange(full, full))
    }

    @Test
    fun hours_widerWindow_isWidening() {
        val base = everyDay(8 * 60, 19 * 60)
        assertTrue(Governance.isWideningSettingsChange(base, everyDay(7 * 60 + 45, 19 * 60)))
        assertTrue(Governance.isWideningSettingsChange(base, everyDay(8 * 60, 19 * 60 + 15)))
    }

    @Test
    fun hours_narrowerWindow_isNotWidening() {
        val base = everyDay(8 * 60, 19 * 60)
        assertFalse(Governance.isWideningSettingsChange(base, everyDay(9 * 60, 18 * 60)))
        assertFalse(Governance.isWideningSettingsChange(base, Settings(callWindows = emptyMap())))
        assertFalse(Governance.isWideningSettingsChange(base, base))
    }

    @Test
    fun hours_fromClosedToAnything_isWidening() {
        assertTrue(Governance.isWideningSettingsChange(Settings(callWindows = emptyMap()), everyDay(10 * 60, 11 * 60)))
    }

    @Test
    fun hours_windowCrossingMidnight_countsOnTheNextDay() {
        // Lundi 20:00-01:00 autorise mardi 00:30.
        val monday = Settings(callWindows = mapOf(1 to listOf(DailyWindow(20 * 60, 60))))
        val tuesdayEarly = Settings(callWindows = mapOf(2 to listOf(DailyWindow(0, 60))))
        assertFalse(Governance.isWideningSettingsChange(monday, tuesdayEarly))
        assertTrue(Governance.isWideningSettingsChange(tuesdayEarly, monday))
        // Dimanche 23:00-00:30 deborde sur lundi.
        val sunday = Settings(callWindows = mapOf(7 to listOf(DailyWindow(23 * 60, 30))))
        assertTrue(Governance.allowedMinutes(sunday).getValue(1)[10])
    }

    @Test
    fun limits_raised_isWidening_loweredIsNot() {
        val base = Settings()
        assertTrue(Governance.isWideningSettingsChange(base, base.copy(maxCallMinutes = base.maxCallMinutes + 5)))
        assertTrue(Governance.isWideningSettingsChange(base, base.copy(maxAttemptsPer10Min = base.maxAttemptsPer10Min + 1)))
        assertFalse(Governance.isWideningSettingsChange(base, base.copy(maxCallMinutes = 5, maxAttemptsPer10Min = 1)))
    }

    @Test
    fun ringDurationAndTextMode_areNotWidening() {
        val base = Settings()
        assertFalse(Governance.isWideningSettingsChange(base, base.copy(ringTimeoutSeconds = 90)))
        assertFalse(Governance.isWideningSettingsChange(base, base.copy(textMode = TextMode.NONE)))
    }

    @Test
    fun pause_isNeverWidening() {
        val paused = Settings(pauseUntilEpochMs = 1_000_000L)
        assertFalse(Governance.isWideningSettingsChange(paused, paused.copy(pauseUntilEpochMs = 0L)))
    }

    @Test
    fun invalidWindows_areIgnored() {
        val bad = Settings(callWindows = mapOf(1 to listOf(DailyWindow(-5, 99_999)), 9 to listOf(DailyWindow(0, 60))))
        assertFalse(Governance.isWideningSettingsChange(Settings(callWindows = emptyMap()), bad))
    }
}
