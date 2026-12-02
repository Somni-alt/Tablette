package fr.tablette.appels.ui

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.TextMode
import java.util.Locale

/*
 * Words shown in big letters and sentences spoken to the child.
 * Words are only a reading aid: every screen also carries a photo or pictogram, a colour and a voice.
 */

/** Word shown under a contact's photo, or null when words are turned off. */
fun displayWord(contact: Contact, mode: TextMode): String? =
    displayWord(contact.label.ifBlank { contact.displayName }, mode)

/** Same rule for fixed words (APPELER, DODO). */
fun displayWord(word: String, mode: TextMode): String? {
    val w = word.trim()
    if (w.isEmpty()) return null
    return when (mode) {
        TextMode.UPPERCASE -> w.uppercase(Locale.FRANCE)
        // Premiere lettre en majuscule, le reste en minuscules : "MAMIE" -> "Mamie".
        TextMode.LOWERCASE -> w.lowercase(Locale.FRANCE).replaceFirstChar { it.titlecase(Locale.FRANCE) }
        TextMode.NONE -> null
    }
}

/** Fixed words shown on the child screens. */
object Words {
    const val CALL = "APPELER"
    const val SLEEP = "DODO"
}

/** Sentences spoken by text-to-speech when no recorded prompt exists. All in French. */
object Voice {
    fun confirm(name: String) = "Tu veux appeler $name ?"
    fun incoming(name: String) = "$name t'appelle !"

    fun sleeping(name: String, tomorrow: Boolean) =
        if (tomorrow) "$name dort, on l'appellera demain" else "$name dort, on l'appellera plus tard"

    fun paused(name: String) = "$name se repose, on l'appellera plus tard"
    fun tooManyAttempts(name: String) = "On a déjà appelé $name, on réessaiera plus tard"
    fun cannotCallNow(name: String) = "On ne peut pas appeler $name maintenant, on réessaiera plus tard"

    const val NO_NETWORK = "La tablette n'a pas de réseau"
    const val NOT_READY = "La tablette n'est pas prête, demande à papa ou maman"
    const val LOW_BATTERY = "Branche-moi"
    const val SOMETHING_WENT_WRONG = "Ça n'a pas marché. Demande à papa ou maman de t'aider."

    /** Sentence for the end-of-call screen, or null for silence. */
    fun ended(name: String?, outcome: CallOutcome, direction: CallDirection): String? {
        val outgoing = direction == CallDirection.CHILD_TO_CONTACT
        return when (outcome) {
            CallOutcome.COMPLETED -> if (name != null) "Au revoir $name !" else "Au revoir !"
            CallOutcome.TIME_LIMIT ->
                if (name != null) "C'est l'heure de dire au revoir. Au revoir $name !"
                else "C'est l'heure de dire au revoir. Au revoir !"
            CallOutcome.NO_ANSWER -> when {
                !outgoing -> if (name != null) "On rappellera $name plus tard" else null
                name != null -> "$name n'a pas répondu, on réessaiera plus tard"
                else -> "Personne n'a répondu, on réessaiera plus tard"
            }
            CallOutcome.DECLINED -> when {
                !outgoing -> "D'accord !" // l'enfant a appuye sur le bouton rouge
                name != null -> "$name ne peut pas répondre, on réessaiera plus tard"
                else -> "On ne peut pas appeler maintenant, on réessaiera plus tard"
            }
            CallOutcome.BUSY ->
                if (name != null) "$name est déjà au téléphone, on réessaiera plus tard"
                else "On ne peut pas appeler maintenant, on réessaiera plus tard"
            CallOutcome.SIGNAL_UNAVAILABLE -> SOMETHING_WENT_WRONG
            // Appel de l'enfant refuse par les regles : le moteur dit deja la raison precise
            // ("Papa dort, on l'appellera demain"), il ne faut pas la couper.
            CallOutcome.DENIED_BY_RULES -> null
            CallOutcome.CANCELLED ->
                if (!outgoing && name != null) "$name a raccroché, on rappellera plus tard" else null
        }
    }
}
