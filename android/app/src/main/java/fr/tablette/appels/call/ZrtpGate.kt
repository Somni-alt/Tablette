package fr.tablette.appels.call

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.Contact

/*
 * Porte ZRTP (docs/securite.md 3.4 et 3.6) : logique pure, sans Android ni Linphone,
 * pour pouvoir la tester unitairement. LinphoneEngine construit un GateInput
 * a partir de l'appel EN COURS (jamais d'un appel precedent) et du contact relu dans
 * le depot a chaque evaluation, puis applique la decision.
 */

/** Snapshot of the security state of ONE call, read fresh at every evaluation. */
data class GateInput(
    /** The media of this call is effectively encrypted by ZRTP (not SRTP/SDES, not clear). */
    val isZrtp: Boolean,
    /** ZRTP reports the SAS as verified (flag kept in the ZRTP cache after the in-person ceremony). */
    val sasVerified: Boolean,
    /** ZRTP detected a cache mismatch (possible man-in-the-middle or reinstalled peer). */
    val cacheMismatch: Boolean,
    /** Time since the call was answered (incoming) or connected (outgoing). */
    val elapsedMs: Long,
    /** Settings.zrtpGateTimeoutSeconds, in ms. */
    val timeoutMs: Long,
    /** Face-to-face verification call placed from admin mode. */
    val isVerificationCall: Boolean,
    /**
     * The contact still exists, still has this exact SIP address, and still has the right for this
     * direction (see [ContactCheck.stillAllowed]). Re-read at every evaluation (securite 3.6).
     */
    val contactAllowed: Boolean = true,
    /** Contact.zrtpVerifiedOnce, re-read at every evaluation: the parents still trust this contact. */
    val contactVerified: Boolean = true,
    /** The SAS of this call differs from the one pinned when the gate first opened (new ZRTP session). */
    val sasChanged: Boolean = false,
)

enum class GateDecision {
    /** Camera, microphone, speaker and remote video may open. */
    OPEN,
    /** Keep everything closed and evaluate again later. */
    WAIT,
    /** Hang up now (fail closed). */
    REJECT,
}

object ZrtpGate {

    fun decide(input: GateInput): GateDecision {
        val timedOut = input.elapsedMs >= input.timeoutMs

        // Contact retire, adresse changee ou droit retire pendant l'appel : raccrochage immediat,
        // y compris pour un appel de verification.
        if (!input.contactAllowed) return GateDecision.REJECT

        // Appel de verification : la capture ne s'ouvre JAMAIS. Les deux personnes sont
        // face a face et lisent le code. On attend que l'administrateur marque le code,
        // sauf si ZRTP ne s'est meme pas etabli a temps (rien a verifier).
        // Un cache mismatch n'y raccroche pas : la ceremonie en personne est justement le remede.
        if (input.isVerificationCall) {
            return if (!input.isZrtp && timedOut) GateDecision.REJECT else GateDecision.WAIT
        }

        // Incoherence du cache ZRTP : raccrochage immediat.
        if (input.cacheMismatch) return GateDecision.REJECT

        // Nouvelle session ZRTP (code different de celui de l'ouverture) : raccrochage immediat.
        if (input.sasChanged) return GateDecision.REJECT

        // Les parents ne font plus confiance a ce contact (appareils oublies, adresse changee,
        // codes differents) : il ne pourra pas le redevenir pendant cet appel.
        if (!input.contactVerified) return GateDecision.REJECT

        // Seul cas d'ouverture : ZRTP effectif ET code deja verifie en personne.
        if (input.isZrtp && input.sasVerified) return GateDecision.OPEN

        return if (timedOut) GateDecision.REJECT else GateDecision.WAIT
    }
}

/** Whitelist and rights, re-checked on the current call at every state (securite 3.6). Pure logic. */
object ContactCheck {

    /**
     * True if [stored] (the contact re-read from the repository by id, or null if it was removed)
     * still matches [remoteNormalized] (the normalized remote address of the current call) and
     * still has the right for [direction]. Verification calls (admin mode) only need the address.
     */
    fun stillAllowed(
        stored: Contact?,
        remoteNormalized: String?,
        direction: CallDirection,
        isVerification: Boolean,
    ): Boolean {
        if (stored == null || remoteNormalized == null) return false
        if (stored.sipAddress != remoteNormalized) return false
        if (isVerification) return true
        return when (direction) {
            CallDirection.CONTACT_TO_CHILD -> stored.canCallChild
            CallDirection.CHILD_TO_CONTACT -> stored.childCanCall
        }
    }
}
