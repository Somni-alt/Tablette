package fr.tablette.appels.call

/*
 * Porte ZRTP (docs/securite.md 3.4) : logique pure, sans Android ni Linphone,
 * pour pouvoir la tester unitairement. LinphoneEngine construit un GateInput
 * a partir de l'appel EN COURS (jamais d'un appel precedent) et applique la decision.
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

        // Appel de verification : la capture ne s'ouvre JAMAIS. Les deux personnes sont
        // face a face et lisent le code. On attend que l'administrateur marque le code,
        // sauf si ZRTP ne s'est meme pas etabli a temps (rien a verifier).
        // Un cache mismatch n'y raccroche pas : la ceremonie en personne est justement le remede.
        if (input.isVerificationCall) {
            return if (!input.isZrtp && timedOut) GateDecision.REJECT else GateDecision.WAIT
        }

        // Incoherence du cache ZRTP : raccrochage immediat.
        if (input.cacheMismatch) return GateDecision.REJECT

        // Seul cas d'ouverture : ZRTP effectif ET code deja verifie en personne.
        if (input.isZrtp && input.sasVerified) return GateDecision.OPEN

        return if (timedOut) GateDecision.REJECT else GateDecision.WAIT
    }
}
