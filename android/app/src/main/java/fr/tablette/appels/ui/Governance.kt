package fr.tablette.appels.ui

import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.Settings

/*
 * Gouvernance de l'administration (docs/securite.md 3.10, test T14). Logique pure, testee.
 *
 * Quand les deux parents ont un code, toute modification qui ELARGIT l'acces (nouveau contact,
 * nouvel appareil, droit ajoute, nouvelle verification ZRTP, horaires ou limites plus larges)
 * demande aussi le code de l'autre parent. Retirer ou restreindre reste possible avec un seul code.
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

    /** New contact, new SIP address (= new device to trust), or a call right switched on. */
    fun isWideningContactChange(before: Contact?, after: Contact): Boolean {
        if (before == null) return true
        if (after.sipAddress != before.sipAddress) return true
        if (after.canCallChild && !before.canCallChild) return true
        if (after.childCanCall && !before.childCanCall) return true
        return false
    }

    /**
     * True if [after] allows a call minute that [before] did not, or raises a limit
     * (call duration, attempts, ZRTP gate delay). Lifting a pause is not counted: the pause is a
     * temporary local control, lifting it returns to the hours both parents agreed on.
     */
    fun isWideningSettingsChange(before: Settings, after: Settings): Boolean {
        if (after.maxCallMinutes > before.maxCallMinutes) return true
        if (after.maxAttemptsPer10Min > before.maxAttemptsPer10Min) return true
        if (after.zrtpGateTimeoutSeconds > before.zrtpGateTimeoutSeconds) return true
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
