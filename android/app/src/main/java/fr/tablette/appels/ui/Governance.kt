package fr.tablette.appels.ui

import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.Settings
import java.util.Locale

/*
 * Gouvernance de l'administration (docs/securite.md 3.10, test T14). Logique pure, testee.
 *
 * Quand les deux parents ont un code, toute modification qui ELARGIT l'acces (nouveau contact,
 * nouveau numero, nom change, droit ajoute, horaires ou limites plus larges) demande aussi le
 * code de l'autre parent. Retirer ou restreindre reste possible avec un seul code.
 */
object Governance {

    fun otherSlot(slot: AdminSlot): AdminSlot =
        if (slot == AdminSlot.PARENT_A) AdminSlot.PARENT_B else AdminSlot.PARENT_A

    /**
     * True if [actor] may (re)define the PIN of [target] with no other proof: one's own PIN, or the
     * first creation of the other parent's PIN. Replacing the other parent's existing PIN is refused:
     * the admin log would then attribute one parent's actions to the other.
     */
    fun maySetPin(actor: AdminSlot, target: AdminSlot, targetHasPin: Boolean): Boolean =
        actor == target || !targetHasPin

    /**
     * New contact, new phone number (= another person or phone to trust), new name, or a call right
     * switched on. The name counts: it is written in the address book, shown by Signal, and used to
     * recognise an incoming caller when Signal gives no number.
     */
    fun isWideningContactChange(before: Contact?, after: Contact): Boolean {
        if (before == null) return true
        if (after.phoneNumber != before.phoneNumber) return true
        if (!sameDisplayName(after.displayName, before.displayName)) return true
        if (after.canCallChild && !before.canCallChild) return true
        if (after.childCanCall && !before.childCanCall) return true
        return false
    }

    /**
     * True if [after] allows a call minute that [before] did not, or raises a limit (call duration,
     * attempts). Lifting a pause is not counted: the pause is a temporary local control, lifting it
     * returns to the hours both parents agreed on. The ring duration does not widen access.
     */
    fun isWideningSettingsChange(before: Settings, after: Settings): Boolean {
        if (after.maxCallMinutes > before.maxCallMinutes) return true
        if (after.maxAttemptsPer10Min > before.maxAttemptsPer10Min) return true
        val was = allowedMinutes(before)
        val now = allowedMinutes(after)
        for (day in 1..7) {
            val w = was.getValue(day)
            val n = now.getValue(day)
            for (m in 0 until MINUTES_PER_DAY) if (n[m] && !w[m]) return true
        }
        return false
    }

    /**
     * Allowed minutes per ISO day, with the same rules as DefaultRulesEngine: [start, end), a window
     * with end < start crosses midnight into the next day, invalid windows are ignored.
     */
    internal fun allowedMinutes(s: Settings): Map<Int, BooleanArray> {
        val result = (1..7).associateWith { BooleanArray(MINUTES_PER_DAY) }
        for ((day, windows) in s.callWindows) {
            if (day !in 1..7) continue
            val next = if (day == 7) 1 else day + 1
            for (w in windows) {
                if (w.startMinute !in 0 until MINUTES_PER_DAY || w.endMinute !in 0..MINUTES_PER_DAY) continue
                if (w.startMinute <= w.endMinute) {
                    for (m in w.startMinute until w.endMinute) result.getValue(day)[m] = true
                } else {
                    for (m in w.startMinute until MINUTES_PER_DAY) result.getValue(day)[m] = true
                    for (m in 0 until w.endMinute) result.getValue(next)[m] = true
                }
            }
        }
        return result
    }

    private const val MINUTES_PER_DAY = 24 * 60
}

/** Name compared like ContactRepository.findByDisplayName: case and extra spaces ignored. */
fun normalizedDisplayName(name: String): String =
    name.trim().replace(Regex("\\s+"), " ").lowercase(Locale.FRANCE)

fun sameDisplayName(a: String, b: String): Boolean = normalizedDisplayName(a) == normalizedDisplayName(b)
