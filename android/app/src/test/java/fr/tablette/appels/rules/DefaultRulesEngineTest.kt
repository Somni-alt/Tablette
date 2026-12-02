package fr.tablette.appels.rules

import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.PhoneNumbers
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.SettingsRepository
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultRulesEngineTest {

    // --- Faux depots en memoire --------------------------------------------

    private class FakeContacts(initial: List<Contact>) : ContactRepository {
        private val flow = MutableStateFlow(initial)
        override val contacts: StateFlow<List<Contact>> = flow
        override fun findByPhone(phoneNumber: String): Contact? {
            val n = PhoneNumbers.normalize(phoneNumber) ?: return null
            return flow.value.firstOrNull { it.phoneNumber == n }
        }
        override fun findByDisplayName(name: String): Contact? =
            flow.value.firstOrNull { it.displayName.trim().equals(name.trim(), ignoreCase = true) }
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

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
    private val maman = Contact(id = "maman", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432")
    private val tonton = Contact(
        id = "tonton", displayName = "Tonton", label = "TONTON", phoneNumber = "+33711223344",
        canCallChild = false, childCanCall = false,
    )

    private val contacts = FakeContacts(listOf(papa, maman, tonton))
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
        assertEquals(RuleDecision.Allow, engine.canChildCall(maman, monday10h))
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
        val stranger = Contact(id = "x", displayName = "X", label = "X", phoneNumber = "+33600000000")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(stranger, monday10h))
        // Numero connu mais identifiant inconnu : refuse aussi.
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(papa.copy(id = "x"), monday10h))
    }

    @Test
    fun childCall_forgedNumberIsRefused() {
        // Meme identifiant qu'un contact connu, mais un autre numero.
        val forged = papa.copy(phoneNumber = "+33600000000")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(forged, monday10h))
        val invalid = papa.copy(phoneNumber = "06 12 34 56 7a")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(invalid, monday10h))
        val blank = papa.copy(phoneNumber = "")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(blank, monday10h))
    }

    @Test
    fun childCall_sameNumberInAnotherFormat_isAllowed() {
        assertEquals(RuleDecision.Allow, engine.canChildCall(papa.copy(phoneNumber = "06 12 34 56 78"), monday10h))
    }

    @Test
    fun childCall_changedStoredNumber_refusesTheOldObject() {
        contacts.upsert(papa.copy(phoneNumber = "+33600000000"))
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canChildCall(papa, monday10h))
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
        assertEquals(RuleDecision.Allow, engine.canReceive(maman, monday10h, busy = false))
        assertEquals(RuleDecision.Allow, engine.canReceive(papa, monday10h, busy = false))
    }

    @Test
    fun incoming_unknownCallerRefused() {
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canReceive(null, monday10h, busy = false))
    }

    @Test
    fun incoming_unknownCallerRefusedBeforeEverythingElse() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canReceive(null, at(DayOfWeek.MONDAY, 3), busy = true))
    }

    @Test
    fun incoming_contactNotInRepositoryRefused() {
        val stranger = Contact(id = "x", displayName = "X", label = "X", phoneNumber = "+33600000000")
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canReceive(stranger, monday10h, false))
        // Un objet fabrique avec le numero de Maman mais un autre identifiant.
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canReceive(maman.copy(id = "x"), monday10h, false))
    }

    @Test
    fun incoming_forgedNumberRefused() {
        for (phone in listOf("+33600000000", "", "06 98 76 54 3x", "+330698765432")) {
            assertEquals(phone, denied(DenyReason.NOT_WHITELISTED), engine.canReceive(maman.copy(phoneNumber = phone), monday10h, false))
        }
    }

    @Test
    fun incoming_sameNumberInAnotherFormat_isAllowed() {
        assertEquals(RuleDecision.Allow, engine.canReceive(maman.copy(phoneNumber = "06 98 76 54 32"), monday10h, false))
    }

    @Test
    fun incoming_removedContactRefused() {
        contacts.remove(maman.id)
        assertEquals(denied(DenyReason.NOT_WHITELISTED), engine.canReceive(maman, monday10h, false))
    }

    @Test
    fun incoming_contactNotAllowedToCall() {
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canReceive(tonton, monday10h, false))
    }

    @Test
    fun incoming_staleContactUsesStoredPermission() {
        contacts.upsert(maman.copy(canCallChild = false))
        // L'objet passe dit encore "oui", le depot dit "non" : refuse.
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canReceive(maman, monday10h, false))
    }

    @Test
    fun incoming_permissionCheckedBeforeBusy() {
        assertEquals(denied(DenyReason.NOT_PERMITTED), engine.canReceive(tonton, monday10h, busy = true))
    }

    @Test
    fun incoming_busy() {
        assertEquals(denied(DenyReason.BUSY), engine.canReceive(maman, monday10h, busy = true))
    }

    @Test
    fun incoming_busyCheckedBeforePauseAndHours() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        assertEquals(denied(DenyReason.BUSY), engine.canReceive(maman, at(DayOfWeek.MONDAY, 3), busy = true))
    }

    @Test
    fun incoming_paused() {
        settings.update { it.copy(pauseUntilEpochMs = monday10h + 1) }
        assertEquals(denied(DenyReason.PAUSED), engine.canReceive(maman, monday10h, false))
        assertEquals(RuleDecision.Allow, engine.canReceive(maman, monday10h + 1, false))
    }

    @Test
    fun incoming_pauseCheckedBeforeHours() {
        settings.update { it.copy(pauseUntilEpochMs = Long.MAX_VALUE) }
        assertEquals(denied(DenyReason.PAUSED), engine.canReceive(maman, at(DayOfWeek.SATURDAY, 22), false))
    }

    @Test
    fun incoming_outsideHours() {
        assertEquals(denied(DenyReason.OUTSIDE_CALL_HOURS), engine.canReceive(maman, at(DayOfWeek.SATURDAY, 22), false))
    }

    @Test
    fun incoming_noHoursAtAll_refused() {
        windows() // reglages illisibles : aucune plage (FileSettingsRepository.CLOSED_SETTINGS)
        assertEquals(denied(DenyReason.OUTSIDE_CALL_HOURS), engine.canReceive(maman, monday10h, false))
    }

    @Test
    fun incoming_attemptsDoNotLimitIncomingCalls() {
        repeat(5) { engine.recordAttempt(maman.id, monday10h) }
        assertEquals(RuleDecision.Allow, engine.canReceive(maman, monday10h, false))
    }
}
