package fr.tablette.appels.rules

import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.SettingsRepository
import fr.tablette.appels.core.SipAddresses
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultRulesEngineTest {

    // --- Faux depots en memoire --------------------------------------------

    private class FakeContacts(initial: List<Contact>) : ContactRepository {
        private val flow = MutableStateFlow(initial)
        override val contacts: StateFlow<List<Contact>> = flow
        override fun findBySip(sipAddress: String): Contact? {
            val n = SipAddresses.normalize(sipAddress) ?: return null
            return flow.value.firstOrNull { it.sipAddress == n }
        }
        override fun findById(id: String): Contact? = flow.value.firstOrNull { it.id == id }
        override fun upsert(contact: Contact) {
            flow.value = flow.value.filterNot { it.id == contact.id } + contact
        }
        override fun remove(id: String) {
            flow.value = flow.value.filterNot { it.id == id }
        }
    }

    private class FakeSettings(initial: Settings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settings: StateFlow<Settings> = flow
        override fun update(transform: (Settings) -> Settings) {
            flow.value = transform(flow.value)
        }
    }

    // --- Donnees de test ---------------------------------------------------

    private val zone = ZoneId.of("Europe/Paris")

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", sipAddress = "sip:papa@sip.linphone.org")
    private val mamie = Contact(id = "mamie", displayName = "Mamie", label = "MAMIE", sipAddress = "sip:mamie@sip.linphone.org")
    private val tonton = Contact(
        id = "tonton", displayName = "Tonton", label = "TONTON", sipAddress = "sip:tonton@sip.linphone.org",
        canCallChild = false, childCanCall = false,
    )

    private val contacts = FakeContacts(listOf(papa, mamie, tonton))
    private val settings = FakeSettings(Settings()) // tous les jours 8:00-19:30, 3 tentatives
    private val engine = DefaultRulesEngine(contacts, settings, zone)

    /** Epoch ms for [day] of the week starting Monday 2026-11-30, at hh:mm local time. */
    private fun at(day: DayOfWeek, hour: Int, minute: Int = 0): Long =
        LocalDate.of(2026, 11, 30).with(TemporalAdjusters.nextOrSame(day))
            .atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private val monday10h = at(DayOfWeek.MONDAY, 10)

    private fun windows(vararg pairs: Pair<Int, List<DailyWindow>>) {
        settings.update { it.copy(callWindows = mapOf(*pairs)) }
    }

    private fun w(startH: Int, startM: Int, endH: Int, endM: Int) = DailyWindow(startH * 60 + startM, endH * 60 + endM)

    private fun denied(reason: DenyReason) = RuleDecision.Deny(reason)

    // --- Heures d'appel ----------------------------------------------------

    @Test
    fun defaultHours_startInclusive_endExclusive() {
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 7, 59)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 8, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 19, 29)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 19, 30)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.SUNDAY, 23, 0)))
    }

    @Test
    fun dayWithoutWindows_isOutsideHours() {
        windows(1 to listOf(w(8, 0, 19, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 10)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.TUESDAY, 10)))
    }

    @Test
    fun emptyMap_meansNeverInHours() {
        windows()
        assertFalse(engine.isInCallHours(monday10h))
    }

    @Test
    fun severalWindows_napTimeIsOutside() {
        windows(1 to listOf(w(8, 0, 12, 0), w(14, 30, 19, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 11, 59)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 13, 0)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 14, 29)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 14, 30)))
    }

    @Test
    fun windowCrossingMidnight_coversEveningAndNextMorning() {
        windows(1 to listOf(w(20, 0, 1, 0))) // lundi 20:00 -> mardi 01:00
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 19, 59)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 20, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 23, 59)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.TUESDAY, 0, 30)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.TUESDAY, 1, 0)))
        // Le lundi matin releve de la fenetre du dimanche, qui n'existe pas ici.
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 0, 30)))
    }

    @Test
    fun windowCrossingMidnight_sundayWrapsToMonday() {
        windows(7 to listOf(w(22, 0, 2, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.SUNDAY, 23, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 1, 59)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 2, 0)))
    }

    @Test
    fun fullDayWindow_coversMidnightMinute() {
        windows(1 to listOf(DailyWindow(0, 24 * 60)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 0, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 23, 59)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.TUESDAY, 0, 0)))
    }

    @Test
    fun emptyOrInvalidWindows_areIgnored() {
        windows(1 to listOf(DailyWindow(600, 600), DailyWindow(-60, 2000), DailyWindow(5000, 10)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.MONDAY, 10)))
        assertFalse(engine.isInCallHours(at(DayOfWeek.TUESDAY, 0, 5)))
    }

    @Test
    fun callHours_useTheConfiguredZone() {
        // 10:00 a Paris = 09:00 UTC (heure d'hiver).
        val utcEngine = DefaultRulesEngine(contacts, settings, ZoneId.of("UTC"))
        windows(1 to listOf(w(10, 0, 11, 0)))
        assertTrue(engine.isInCallHours(at(DayOfWeek.MONDAY, 10, 30)))
        assertFalse(utcEngine.isInCallHours(at(DayOfWeek.MONDAY, 10, 30)))
    }

    // --- Pause -------------------------------------------------------------

    @Test
    fun pause_activeUntilItsEnd() {
        assertFalse(engine.isPaused(monday10h))
        settings.update { it.copy(pauseUntilEpochMs = monday10h + 30 * 60_000L) }
        assertTrue(engine.isPaused(monday10h))
        assertTrue(engine.isPaused(monday10h + 30 * 60_000L - 1))
        assertFalse(engine.isPaused(monday10h + 30 * 60_000L))
    }

    // --- L'enfant appelle --------------------------------------------------

    @Test
    fun childCall_allowedInHours() {
        assertEquals(RuleDecision.Allow, engine.canChildCall(papa, monday10h))
    }

    @Test
    fun childCall_notPermitted() {
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canChildCall(tonton, monday10h))
    }

    @Test
    fun childCall_permissionCheckedBeforePauseAndHours() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canChildCall(tonton, at(DayOfWeek.MONDAY, 3)))
    }

    @Test
    fun childCall_paused() {
        settings.update { it.copy(pauseUntilEpochMs = monday10h + 60_000L) }
        assertEquals(denied(DenyReason.PAUSED), engine.canChildCall(papa, monday10h))
        assertEquals(RuleDecision.Allow, engine.canChildCall(papa, monday10h + 60_000L))
    }

    @Test
    fun childCall_pauseCheckedBeforeHours() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        assertEquals(denied(DenyReason.PAUSED), engine.canChildCall(papa, at(DayOfWeek.MONDAY, 3)))
    }

    @Test
    fun childCall_outsideHours() {
        assertEquals(denied(DenyReason.OUTSIDE_CALL_HOURS), engine.canChildCall(papa, at(DayOfWeek.MONDAY, 21)))
    }

    @Test
    fun childCall_tooManyAttemptsInTenMinutes() {
        val t0 = monday10h
        repeat(3) { i ->
            assertEquals(RuleDecision.Allow, engine.canChildCall(papa, t0 + i * 60_000L))
            engine.recordAttempt(papa.id, t0 + i * 60_000L)
        }
        // 4e tentative en moins de 10 minutes : refusee.
        assertEquals(denied(DenyReason.TOO_MANY_ATTEMPTS), engine.canChildCall(papa, t0 + 3 * 60_000L))
        // Encore refusee juste avant les 10 minutes apres la premiere.
        assertEquals(denied(DenyReason.TOO_MANY_ATTEMPTS), engine.canChildCall(papa, t0 + 10 * 60_000L - 1))
        // La premiere tentative sort de la fenetre : de nouveau permis.
        assertEquals(RuleDecision.Allow, engine.canChildCall(papa, t0 + 10 * 60_000L))
    }

    @Test
    fun childCall_attemptsAreCountedPerContact() {
        repeat(3) { engine.recordAttempt(papa.id, monday10h) }
        assertEquals(denied(DenyReason.TOO_MANY_ATTEMPTS), engine.canChildCall(papa, monday10h))
        assertEquals(RuleDecision.Allow, engine.canChildCall(mamie, monday10h))
    }

    @Test
    fun childCall_attemptLimitFollowsSettings() {
        settings.update { it.copy(maxAttemptsPer10Min = 1) }
        assertEquals(RuleDecision.Allow, engine.canChildCall(papa, monday10h))
        engine.recordAttempt(papa.id, monday10h)
        assertEquals(denied(DenyReason.TOO_MANY_ATTEMPTS), engine.canChildCall(papa, monday10h + 1_000L))
    }

    @Test
    fun childCall_unknownContactIsRefused() {
        val stranger = Contact(id = "x", displayName = "X", label = "X", sipAddress = "sip:x@sip.linphone.org")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(stranger, monday10h))
    }

    @Test
    fun childCall_forgedAddressIsRefused() {
        // Meme identifiant qu'un contact connu, mais une autre adresse.
        val forged = papa.copy(sipAddress = "sip:evil@evil.com")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(forged, monday10h))
        val invalid = papa.copy(sipAddress = "sip:papa@sip.linphone.org@evil.com")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(invalid, monday10h))
    }

    @Test
    fun childCall_staleContactUsesStoredPermission() {
        contacts.upsert(papa.copy(childCanCall = false))
        // L'objet passe dit encore "oui", le depot dit "non" : refuse.
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canChildCall(papa, monday10h))
    }

    @Test
    fun childCall_removedContactIsRefused() {
        contacts.remove(papa.id)
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(papa, monday10h))
    }

    // --- Un contact appelle ------------------------------------------------

    @Test
    fun incoming_knownContactAllowed() {
        val (decision, contact) = engine.canReceive("sip:mamie@sip.linphone.org", monday10h, busy = false)
        assertEquals(RuleDecision.Allow, decision)
        assertEquals(mamie, contact)
    }

    @Test
    fun incoming_addressIsNormalisedBeforeLookup() {
        val (decision, contact) = engine.canReceive("\"Mamie\" <SIP:Mamie@sip.linphone.org:5061;transport=tls>", monday10h, false)
        assertEquals(RuleDecision.Allow, decision)
        assertEquals(mamie, contact)
    }

    @Test
    fun incoming_unknownAddressRefused() {
        val (decision, contact) = engine.canReceive("sip:inconnu@sip.linphone.org", monday10h, false)
        assertEquals(denied(DenyReason.NOT_WHITELISTED), decision)
        assertNull(contact)
    }

    @Test
    fun incoming_invalidAddressRefused() {
        for (raw in listOf("", "mamie@sip.linphone.org", "sip:ma%6Dmie@sip.linphone.org", "sip:mamie")) {
            val (decision, contact) = engine.canReceive(raw, monday10h, false)
            assertEquals(raw, denied(DenyReason.NOT_WHITELISTED), decision)
            assertNull(raw, contact)
        }
    }

    @Test
    fun incoming_spoofingAttemptsRefused() {
        for (raw in listOf(
            "sip:mamie@sip.linphone.org@evil.com",
            "sip:mamie@evil.com;x=@sip.linphone.org",
            "sip:mamie@sip.linphone.org.evil.com",
            "<sip:mamie@sip.linphone.org> <sip:evil@evil.com>",
            "sip:mаmie@sip.linphone.org",
        )) {
            val (decision, contact) = engine.canReceive(raw, monday10h, false)
            assertEquals(raw, denied(DenyReason.NOT_WHITELISTED), decision)
            assertNull(raw, contact)
        }
    }

    @Test
    fun incoming_contactNotAllowedToCall() {
        val (decision, contact) = engine.canReceive("sip:tonton@sip.linphone.org", monday10h, false)
        assertEquals(denied(DenyReason.NOT_PERMITTED), decision)
        assertEquals(tonton, contact)
    }

    @Test
    fun incoming_permissionCheckedBeforeBusy() {
        val (decision, _) = engine.canReceive("sip:tonton@sip.linphone.org", monday10h, busy = true)
        assertEquals(denied(DenyReason.NOT_PERMITTED), decision)
    }

    @Test
    fun incoming_busy() {
        val (decision, contact) = engine.canReceive("sip:mamie@sip.linphone.org", monday10h, busy = true)
        assertEquals(denied(DenyReason.BUSY), decision)
        assertEquals(mamie, contact)
    }

    @Test
    fun incoming_busyCheckedBeforePauseAndHours() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        val (decision, _) = engine.canReceive("sip:mamie@sip.linphone.org", at(DayOfWeek.MONDAY, 3), busy = true)
        assertEquals(denied(DenyReason.BUSY), decision)
    }

    @Test
    fun incoming_paused() {
        settings.update { it.copy(pauseUntilEpochMs = monday10h + 1) }
        val (decision, contact) = engine.canReceive("sip:mamie@sip.linphone.org", monday10h, false)
        assertEquals(denied(DenyReason.PAUSED), decision)
        assertEquals(mamie, contact)
    }

    @Test
    fun incoming_outsideHours() {
        val (decision, contact) = engine.canReceive("sip:mamie@sip.linphone.org", at(DayOfWeek.SATURDAY, 22), false)
        assertEquals(denied(DenyReason.OUTSIDE_CALL_HOURS), decision)
        assertEquals(mamie, contact)
    }

    @Test
    fun incoming_attemptsDoNotLimitIncomingCalls() {
        repeat(5) { engine.recordAttempt(mamie.id, monday10h) }
        val (decision, _) = engine.canReceive("sip:mamie@sip.linphone.org", monday10h, false)
        assertEquals(RuleDecision.Allow, decision)
    }
}
