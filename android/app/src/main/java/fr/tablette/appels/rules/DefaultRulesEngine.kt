package fr.tablette.appels.rules

import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.PhoneNumbers
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.RulesEngine
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.SettingsRepository
import java.time.Instant
import java.time.ZoneId

/**
 * Call rules applied by the tablet itself. Pure logic: every time comes from the
 * nowMs argument (no clock inside), so it is fully unit-testable.
 *
 * Call hours: Settings.callWindows maps an ISO day (1 = Monday ... 7 = Sunday) to local
 * windows [startMinute, endMinute). A window with end < start crosses midnight: it covers
 * its own day from start to 24:00, then the NEXT day from 00:00 to end
 * (for example Friday 20:00-01:00 also allows Saturday 00:30). start == end is empty.
 * Windows with out-of-range minutes are ignored (fail closed).
 */
class DefaultRulesEngine(
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : RulesEngine {

    /** Timestamps of recent outgoing attempts, per contact id. Memory only. */
    private val attempts = HashMap<String, MutableList<Long>>()
    private val lock = Any()

    /**
     * Order of checks: whitelist, permission, pause, call hours, attempt limit.
     * The contact is re-read from the repository by id: a stale or forged Contact object
     * (unknown id, different phone number, permission since removed) is refused.
     */
    override fun canChildCall(contact: Contact, nowMs: Long): RuleDecision {
        val stored = storedMatch(contact) ?: return deny(DenyReason.NOT_WHITELISTED)
        if (!stored.childCanCall || !contact.childCanCall) return deny(DenyReason.NOT_PERMITTED)
        val s = settings.settings.value
        if (isPaused(s, nowMs)) return deny(DenyReason.PAUSED)
        if (!isInCallHours(s, nowMs)) return deny(DenyReason.OUTSIDE_CALL_HOURS)
        // L'appel en cours serait la tentative numero (recentes + 1) : refuse au-dela du maximum.
        if (recentAttempts(stored.id, nowMs) >= s.maxAttemptsPer10Min) return deny(DenyReason.TOO_MANY_ATTEMPTS)
        return RuleDecision.Allow
    }

    /**
     * Order of checks: whitelist, permission, busy, pause, call hours.
     * [caller] is the contact the call module recognised in Signal's notification; null (unknown
     * caller, group call) is always refused. Like [canChildCall], it is re-read from the
     * repository by id and must still have the same phone number.
     */
    override fun canReceive(caller: Contact?, nowMs: Long, busy: Boolean): RuleDecision {
        if (caller == null) return deny(DenyReason.NOT_WHITELISTED)
        val stored = storedMatch(caller) ?: return deny(DenyReason.NOT_WHITELISTED)
        if (!stored.canCallChild || !caller.canCallChild) return deny(DenyReason.NOT_PERMITTED)
        if (busy) return deny(DenyReason.BUSY)
        val s = settings.settings.value
        if (isPaused(s, nowMs)) return deny(DenyReason.PAUSED)
        if (!isInCallHours(s, nowMs)) return deny(DenyReason.OUTSIDE_CALL_HOURS)
        return RuleDecision.Allow
    }

    override fun recordAttempt(contactId: String, nowMs: Long) {
        synchronized(lock) {
            val list = attempts.getOrPut(contactId) { mutableListOf() }
            list += nowMs
            list.removeAll { it <= nowMs - ATTEMPT_WINDOW_MS }
        }
    }

    override fun isInCallHours(nowMs: Long): Boolean = isInCallHours(settings.settings.value, nowMs)

    override fun isPaused(nowMs: Long): Boolean = isPaused(settings.settings.value, nowMs)

    private fun isPaused(s: Settings, nowMs: Long): Boolean = nowMs < s.pauseUntilEpochMs

    private fun isInCallHours(s: Settings, nowMs: Long): Boolean {
        val local = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = local.dayOfWeek.value
        val yesterday = if (today == 1) 7 else today - 1
        val minute = local.hour * 60 + local.minute

        val inToday = s.callWindows[today].orEmpty().filter(::isValid).any { w ->
            if (w.startMinute <= w.endMinute) minute >= w.startMinute && minute < w.endMinute
            else minute >= w.startMinute // fenetre qui passe minuit : partie avant minuit
        }
        if (inToday) return true
        // Partie apres minuit d'une fenetre commencee la veille.
        return s.callWindows[yesterday].orEmpty().filter(::isValid).any { w ->
            w.endMinute < w.startMinute && minute < w.endMinute
        }
    }

    private fun isValid(w: DailyWindow): Boolean =
        w.startMinute in 0 until MINUTES_PER_DAY && w.endMinute in 0..MINUTES_PER_DAY

    /** Attempts to this contact in the 10 minutes before nowMs (nowMs included). */
    private fun recentAttempts(contactId: String, nowMs: Long): Int = synchronized(lock) {
        attempts[contactId]?.count { it > nowMs - ATTEMPT_WINDOW_MS && it <= nowMs } ?: 0
    }

    /** The stored contact with the same id AND the same normalised phone number, or null. */
    private fun storedMatch(contact: Contact): Contact? {
        val stored = contacts.findById(contact.id) ?: return null
        val phone = PhoneNumbers.normalize(contact.phoneNumber) ?: return null
        return if (phone == PhoneNumbers.normalize(stored.phoneNumber)) stored else null
    }

    private fun deny(reason: DenyReason): RuleDecision = RuleDecision.Deny(reason)

    companion object {
        const val ATTEMPT_WINDOW_MS = 10 * 60_000L
        private const val MINUTES_PER_DAY = 24 * 60
    }
}
