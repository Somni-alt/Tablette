package fr.tablette.appels.ui

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.PhoneNumbers
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.SignalStatus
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
        Contact(id = "c1", displayName = name, label = label, phoneNumber = "+33612345678")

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
        assertEquals(
            "C'est l'heure de dire au revoir. Au revoir Maman !",
            Voice.ended("Maman", CallOutcome.TIME_LIMIT, CallDirection.CONTACT_TO_CHILD),
        )
    }

    @Test
    fun everyOutcomeHasAVoiceForAnOutgoingCallExceptCancelAndRulesRefusal() {
        // DENIED_BY_RULES : la raison precise est dite par le moteur (CallStateMachine.denyText).
        val silent = setOf(CallOutcome.CANCELLED, CallOutcome.DENIED_BY_RULES)
        for (outcome in CallOutcome.entries) {
            val text = Voice.ended("Papa", outcome, CallDirection.CHILD_TO_CONTACT)
            if (outcome in silent) assertNull(outcome.name, text) else assertTrue(outcome.name, !text.isNullOrBlank())
        }
    }

    @Test
    fun signalUnavailableAsksForAParent() {
        val text = Voice.ended("Papa", CallOutcome.SIGNAL_UNAVAILABLE, CallDirection.CHILD_TO_CONTACT)
        assertEquals(Voice.SOMETHING_WENT_WRONG, text)
        assertTrue(Voice.NOT_READY.contains("demande à papa ou maman"))
    }

    // --- Signal checklist (admin) -------------------------------------------

    private val papa = Contact(id = "p", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678", position = 0)
    private val maman = Contact(id = "m", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432", position = 1)

    private val allGood = SignalStatus(
        installed = true,
        versionName = "7.60.3",
        buildAgeDays = 12,
        notificationAccess = true,
        canReturnToForeground = true,
        canPlaceCalls = true,
        videoCallRowFound = mapOf("p" to true, "m" to true),
    )

    @Test
    fun checklistAllGreenWhenEverythingIsSet() {
        val items = signalChecklist(allGood, listOf(maman, papa))
        assertTrue(items.all { it.ok })
        // Une ligne video par contact, dans l'ordre de l'accueil.
        val rows = items.filter { it.label.startsWith("Ligne vidéo") }.map { it.label }
        assertEquals(listOf("Ligne vidéo Signal : Papa", "Ligne vidéo Signal : Maman"), rows)
        assertTrue(allGood.ready)
    }

    @Test
    fun checklistFlagsEachMissingPiece() {
        val status = allGood.copy(
            buildAgeDays = 75,
            canReturnToForeground = false,
            videoCallRowFound = mapOf("p" to true),
        )
        val bad = signalChecklist(status, listOf(papa, maman)).filter { !it.ok }.map { it.label }
        assertEquals(
            listOf("Âge de la version", "Retour au premier plan après un appel", "Ligne vidéo Signal : Maman"),
            bad,
        )
        // Sans retour au premier plan, l'enfant resterait dans Signal apres l'appel : pas prete.
        assertFalse(status.ready)
        assertFalse(allGood.copy(canReturnToForeground = false).ready)
    }

    @Test
    fun checklistWithoutSignal() {
        val items = signalChecklist(SignalStatus(), listOf(papa))
        assertFalse(items.first().ok)
        assertEquals("non", items.first().value)
        assertTrue(items.none { it.label == "Âge de la version" })
        assertFalse(SignalStatus().ready)
    }

    @Test
    fun buildAgeLabels() {
        assertEquals("inconnu", buildAgeLabel(null))
        assertEquals("1 jour", buildAgeLabel(1))
        assertEquals("60 jours", buildAgeLabel(60))
        assertEquals("61 jours : mise à jour nécessaire", buildAgeLabel(61))
        assertEquals("90 jours : version expirée, mise à jour urgente", buildAgeLabel(90))
    }

    // --- Contact form (admin) -----------------------------------------------

    @Test
    fun frenchNumberIsAccepted() {
        val normalized = PhoneNumbers.normalize("06 12 34 56 78")
        assertEquals("+33612345678", normalized)
        assertNull(contactFormProblem("new", "Tonton", PhoneNumbers.normalize("07.11.22.33.44"), listOf(papa)))
    }

    @Test
    fun contactFormRefusesBadInput() {
        val contacts = listOf(papa, maman)
        assertEquals("Le nom est obligatoire.", contactFormProblem("new", "  ", "+33711223344", contacts))
        assertTrue(contactFormProblem("new", "x".repeat(41), "+33711223344", contacts)!!.startsWith("Nom trop long"))
        assertTrue(contactFormProblem("new", "Tonton", PhoneNumbers.normalize("12345"), contacts)!!.startsWith("Numéro invalide"))
    }

    @Test
    fun contactFormRefusesDuplicates() {
        val contacts = listOf(papa, maman)
        // Nom unique : c'est ainsi que Signal affiche l'appelant (casse et espaces ignores).
        assertTrue(contactFormProblem("new", " PAPA ", "+33711223344", contacts)!!.contains("autre contact"))
        assertEquals(
            "Ce numéro est déjà celui de Maman.",
            contactFormProblem("new", "Tonton", "+33698765432", contacts),
        )
    }

    @Test
    fun editingAContactIsNotADuplicateOfItself() {
        assertNull(contactFormProblem("p", "Papa", "+33612345678", listOf(papa, maman)))
    }

    @Test
    fun phoneDisplayFormat() {
        assertEquals("+33 6 12 34 56 78", formatPhoneForDisplay("+33612345678"))
        assertEquals("+4915112345678", formatPhoneForDisplay("+4915112345678"))
    }

    @Test
    fun displayNameNormalisation() {
        assertTrue(sameDisplayName("Papa", "  papa "))
        assertTrue(sameDisplayName("Mamie  Jo", "mamie jo"))
        assertFalse(sameDisplayName("Papa", "Papy"))
    }

    @Test
    fun voiceThrottle() {
        val throttle = VoiceThrottle(60_000)
        assertTrue(throttle.ready(1_000_000))
        assertFalse(throttle.ready(1_030_000))
        assertTrue(throttle.ready(1_060_000))
    }
}
