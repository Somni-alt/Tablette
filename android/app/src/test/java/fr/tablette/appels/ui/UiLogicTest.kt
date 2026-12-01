package fr.tablette.appels.ui

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.TextMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class UiLogicTest {

    private val paris = ZoneId.of("Europe/Paris")

    private fun contact(label: String, name: String = "Papa") =
        Contact(id = "c1", displayName = name, label = label, sipAddress = "sip:papa@sip.linphone.org")

    private fun at(text: String): Long =
        LocalDateTime.parse(text).atZone(paris).toInstant().toEpochMilli()

    // --- Labels -------------------------------------------------------------

    @Test
    fun uppercaseMode() {
        assertEquals("MAMIE", displayWord(contact("Mamie"), TextMode.UPPERCASE))
    }

    @Test
    fun lowercaseModeCapitalisesFirstLetterOnly() {
        assertEquals("Mamie", displayWord(contact("MAMIE"), TextMode.LOWERCASE))
        assertEquals("Élodie", displayWord(contact("ÉLODIE"), TextMode.LOWERCASE))
    }

    @Test
    fun noneModeShowsNoWord() {
        assertNull(displayWord(contact("PAPA"), TextMode.NONE))
        assertNull(displayWord(Words.CALL, TextMode.NONE))
    }

    @Test
    fun blankLabelFallsBackToDisplayName() {
        assertEquals("PAPA", displayWord(contact("  ", name = "Papa"), TextMode.UPPERCASE))
    }

    @Test
    fun fixedWordsFollowTheMode() {
        assertEquals("APPELER", displayWord(Words.CALL, TextMode.UPPERCASE))
        assertEquals("Dodo", displayWord(Words.SLEEP, TextMode.LOWERCASE))
    }

    // --- Hidden gesture -----------------------------------------------------

    @Test
    fun fourCornersInOrderWithinSixSecondsTrigger() {
        val seq = CornerSequence()
        assertFalse(seq.onCorner(Corner.TOP_LEFT, 0))
        assertFalse(seq.onCorner(Corner.TOP_RIGHT, 1_000))
        assertFalse(seq.onCorner(Corner.BOTTOM_RIGHT, 2_000))
        assertTrue(seq.onCorner(Corner.BOTTOM_LEFT, 5_900))
    }

    @Test
    fun tooSlowSequenceDoesNotTrigger() {
        val seq = CornerSequence()
        seq.onCorner(Corner.TOP_LEFT, 0)
        seq.onCorner(Corner.TOP_RIGHT, 2_000)
        seq.onCorner(Corner.BOTTOM_RIGHT, 4_000)
        assertFalse(seq.onCorner(Corner.BOTTOM_LEFT, 6_500))
    }

    @Test
    fun wrongCornerRestartsTheSequence() {
        val seq = CornerSequence()
        seq.onCorner(Corner.TOP_LEFT, 0)
        seq.onCorner(Corner.BOTTOM_RIGHT, 500) // mauvais ordre
        assertFalse(seq.onCorner(Corner.BOTTOM_LEFT, 1_000))
        // Un coin haut-gauche relance une nouvelle sequence.
        seq.onCorner(Corner.TOP_LEFT, 2_000)
        seq.onCorner(Corner.TOP_RIGHT, 2_500)
        seq.onCorner(Corner.BOTTOM_RIGHT, 3_000)
        assertTrue(seq.onCorner(Corner.BOTTOM_LEFT, 3_500))
    }

    @Test
    fun cornerZones() {
        assertEquals(Corner.TOP_LEFT, cornerAt(10f, 10f, 1000f, 600f, 72f))
        assertEquals(Corner.TOP_RIGHT, cornerAt(990f, 5f, 1000f, 600f, 72f))
        assertEquals(Corner.BOTTOM_RIGHT, cornerAt(950f, 590f, 1000f, 600f, 72f))
        assertEquals(Corner.BOTTOM_LEFT, cornerAt(0f, 599f, 1000f, 600f, 72f))
        assertNull(cornerAt(500f, 300f, 1000f, 600f, 72f))
        assertNull(cornerAt(10f, 300f, 1000f, 600f, 72f))
    }

    // --- Home grid ----------------------------------------------------------

    @Test
    fun homeGridShapes() {
        assertEquals(2 to 3, homeGridShape(6, landscape = true))
        assertEquals(3 to 2, homeGridShape(6, landscape = false))
        assertEquals(2 to 2, homeGridShape(4, landscape = true))
        assertEquals(1 to 3, homeGridShape(3, landscape = true))
        assertEquals(2 to 1, homeGridShape(2, landscape = false))
        assertEquals(1 to 1, homeGridShape(1, landscape = true))
        assertEquals(2 to 3, homeGridShape(9, landscape = true)) // jamais plus de 6 tuiles
    }

    // --- PIN ----------------------------------------------------------------

    @Test
    fun pinFormat() {
        assertFalse(isValidPinFormat("12345"))
        assertTrue(isValidPinFormat("472913"))
        assertTrue(isValidPinFormat("472913472913"))
        assertFalse(isValidPinFormat("4729134729131"))
        assertFalse(isValidPinFormat("47291a"))
    }

    @Test
    fun tooSimplePins() {
        assertTrue(isTooSimplePin("000000"))
        assertTrue(isTooSimplePin("123456"))
        assertTrue(isTooSimplePin("987654"))
        assertFalse(isTooSimplePin("472913"))
    }

    @Test
    fun lockoutDuration() {
        assertEquals("30 s", formatDuration(29_500))
        assertEquals("2 min 05 s", formatDuration(125_000))
    }

    // --- Time helpers -------------------------------------------------------

    @Test
    fun nextSevenAmIsTodayBeforeSevenAndTomorrowAfter() {
        assertEquals(at("2026-12-01T07:00"), nextSevenAm(at("2026-12-01T05:30"), paris))
        assertEquals(at("2026-12-02T07:00"), nextSevenAm(at("2026-12-01T07:00"), paris))
        assertEquals(at("2026-12-02T07:00"), nextSevenAm(at("2026-12-01T21:00"), paris))
    }

    @Test
    fun sleepingVoiceSaysTomorrowOnlyAfterTheLastWindow() {
        val settings = Settings() // 8:00 - 19:30 tous les jours
        assertTrue(hasWindowLaterToday(settings, at("2026-12-01T06:45"), paris))
        assertFalse(hasWindowLaterToday(settings, at("2026-12-01T20:15"), paris))
    }

    @Test
    fun minuteOfDayFormat() {
        assertEquals("08:00", formatMinuteOfDay(480))
        assertEquals("19:30", formatMinuteOfDay(1170))
        assertEquals("24:00", formatMinuteOfDay(1440))
    }

    // --- Voice --------------------------------------------------------------

    @Test
    fun endedVoices() {
        assertEquals(
            "Papa n'a pas répondu, on réessaiera plus tard",
            Voice.ended("Papa", CallOutcome.NO_ANSWER, CallDirection.CHILD_TO_CONTACT),
        )
        assertEquals("D'accord !", Voice.ended("Papa", CallOutcome.DECLINED, CallDirection.CONTACT_TO_CHILD))
        assertNull(Voice.ended("Papa", CallOutcome.CANCELLED, CallDirection.CHILD_TO_CONTACT))
        assertEquals("Au revoir !", Voice.ended(null, CallOutcome.COMPLETED, CallDirection.CHILD_TO_CONTACT))
    }

    @Test
    fun voiceThrottle() {
        val throttle = VoiceThrottle(60_000)
        assertTrue(throttle.ready(1_000_000))
        assertFalse(throttle.ready(1_030_000))
        assertTrue(throttle.ready(1_060_000))
    }
}
