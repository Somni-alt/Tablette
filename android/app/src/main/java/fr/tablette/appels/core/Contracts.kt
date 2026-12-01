package fr.tablette.appels.core

import android.app.Activity
import android.view.TextureView
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/*
 * Contrats partages entre les modules. Chaque module implemente ses interfaces
 * dans son propre paquet ; AppGraph (core/AppGraph.kt) les assemble au demarrage.
 * Ne pas modifier ces signatures sans mettre a jour tous les modules.
 */

// ---------------------------------------------------------------------------
// Donnees
// ---------------------------------------------------------------------------

/** Un contact approuve. L'adresse SIP complete est la seule cle de la liste blanche. */
@Serializable
data class Contact(
    val id: String,
    /** Nom utilise par la voix de secours, par exemple "Papa". */
    val displayName: String,
    /** Mot affiche en gros sous la photo, par exemple "PAPA". */
    val label: String,
    /** Adresse SIP complete et normalisee, par exemple "sip:abc123@sip.linphone.org". */
    val sipAddress: String,
    val photoPath: String? = null,
    /** Annonce enregistree : "Tu veux appeler Papa ?" */
    val promptConfirmPath: String? = null,
    /** Annonce enregistree : "Papa t'appelle !" */
    val promptIncomingPath: String? = null,
    /** Ce contact a le droit d'appeler la tablette. */
    val canCallChild: Boolean = true,
    /** L'enfant a le droit d'appeler ce contact. */
    val childCanCall: Boolean = true,
    /**
     * Verifie en personne (ecrit seulement par le moteur d'appel). Requis par la porte ZRTP EN PLUS
     * du cache ZRTP de Linphone : le remettre a false retire la confiance tout de suite.
     */
    val zrtpVerifiedOnce: Boolean = false,
    val position: Int = 0,
)

/** Plage horaire locale, en minutes depuis minuit (fin exclue). */
@Serializable
data class DailyWindow(val startMinute: Int, val endMinute: Int)

enum class TextMode { UPPERCASE, LOWERCASE, NONE }

@Serializable
data class Settings(
    /** Heures d'appel par jour ISO (1 = lundi ... 7 = dimanche). Hors plage : rien ne sonne. */
    val callWindows: Map<Int, List<DailyWindow>> = (1..7).associateWith {
        listOf(DailyWindow(8 * 60, 19 * 60 + 30))
    },
    /** Pause active jusqu'a cet instant (epoch ms). 0 = pas de pause. */
    val pauseUntilEpochMs: Long = 0L,
    val maxCallMinutes: Int = 20,
    /** Nombre maximal de tentatives vers un meme contact sur 10 minutes. */
    val maxAttemptsPer10Min: Int = 3,
    val ringTimeoutSeconds: Int = 45,
    /** Delai maximal pour que ZRTP confirme un appareil verifie, sinon raccrochage. */
    val zrtpGateTimeoutSeconds: Int = 10,
    val textMode: TextMode = TextMode.UPPERCASE,
)

@Serializable
data class SipAccountConfig(
    val username: String,
    val password: String,
    val domain: String = "sip.linphone.org",
)

enum class CallDirection { CHILD_TO_CONTACT, CONTACT_TO_CHILD }

enum class CallOutcome {
    COMPLETED, NO_ANSWER, DECLINED, BUSY, NOT_VERIFIED, NETWORK_ERROR, DENIED_BY_RULES, CANCELLED,
}

@Serializable
data class CallLogEntry(
    val atEpochMs: Long,
    val contactId: String?,
    val sipAddress: String,
    val direction: CallDirection,
    val outcome: CallOutcome,
    val durationSeconds: Long = 0,
)

@Serializable
data class AdminLogEntry(
    val atEpochMs: Long,
    val actor: String,
    val action: String,
    val details: String = "",
)

enum class AdminSlot { PARENT_A, PARENT_B }

// ---------------------------------------------------------------------------
// Stockage (module storage/)
// ---------------------------------------------------------------------------

interface ContactRepository {
    val contacts: StateFlow<List<Contact>>
    /** Recherche par adresse SIP normalisee (voir SipAddresses.normalize). */
    fun findBySip(sipAddress: String): Contact?
    fun findById(id: String): Contact?
    fun upsert(contact: Contact)
    fun remove(id: String)
}

interface SettingsRepository {
    val settings: StateFlow<Settings>
    fun update(transform: (Settings) -> Settings)
}

interface SipAccountRepository {
    fun load(): SipAccountConfig?
    fun save(config: SipAccountConfig)
}

interface CallLogRepository {
    fun append(entry: CallLogEntry)
    fun recent(limit: Int = 50): List<CallLogEntry>
}

/** Journal d'administration en ajout seul. */
interface AdminLog {
    fun append(actor: String, action: String, details: String = "")
    fun entries(): List<AdminLogEntry>
}

interface PinManager {
    fun hasAnyPin(): Boolean
    fun setPin(slot: AdminSlot, pin: String)
    /** Renvoie le parent reconnu, ou null. Applique un delai croissant apres chaque echec. */
    fun verify(pin: String, nowMs: Long = System.currentTimeMillis()): AdminSlot?
    fun lockoutRemainingMs(nowMs: Long = System.currentTimeMillis()): Long
}

// ---------------------------------------------------------------------------
// Regles d'appel (module rules/)
// ---------------------------------------------------------------------------

enum class DenyReason {
    NOT_WHITELISTED, OUTSIDE_CALL_HOURS, PAUSED, NOT_PERMITTED, TOO_MANY_ATTEMPTS, BUSY,
}

sealed interface RuleDecision {
    data object Allow : RuleDecision
    data class Deny(val reason: DenyReason) : RuleDecision
}

interface RulesEngine {
    fun canChildCall(contact: Contact, nowMs: Long): RuleDecision
    /** Decision pour un appel entrant. Renvoie aussi le contact reconnu, s'il existe. */
    fun canReceive(fromSipAddress: String, nowMs: Long, busy: Boolean): Pair<RuleDecision, Contact?>
    fun recordAttempt(contactId: String, nowMs: Long)
    fun isInCallHours(nowMs: Long): Boolean
    fun isPaused(nowMs: Long): Boolean
}

// ---------------------------------------------------------------------------
// Appels (module call/)
// ---------------------------------------------------------------------------

enum class RegistrationState { NONE, IN_PROGRESS, OK, FAILED }

sealed interface CallUiState {
    data object Idle : CallUiState
    data class Outgoing(val contact: Contact) : CallUiState
    data class Incoming(val contact: Contact) : CallUiState
    /** Appel decroche, tout est coupe en attendant la verification ZRTP. */
    data class Verifying(val contact: Contact, val direction: CallDirection) : CallUiState
    data class InCall(val contact: Contact, val startedAtEpochMs: Long) : CallUiState
    data class Ended(val contact: Contact?, val outcome: CallOutcome) : CallUiState
}

interface CallEngine {
    val state: StateFlow<CallUiState>
    val registration: StateFlow<RegistrationState>
    /** Demarre linphone-sdk et l'enregistrement. Idempotent. */
    fun start()
    fun stop()
    /** Appele uniquement depuis un appui de l'enfant sur le bouton vert. */
    fun placeCall(contact: Contact)
    /** Appele uniquement depuis un appui de l'enfant sur le bouton vert. */
    fun answer()
    fun decline()
    fun hangUp()
    fun setVideoViews(remote: TextureView?, preview: TextureView?)

    // Ceremonie de verification en face a face (mode administrateur uniquement).
    /** Code ZRTP (SAS) de l'appel en cours, ou null. */
    fun currentAuthToken(): String?
    fun markCurrentCallVerified(verified: Boolean)
    /** Appel de verification depuis le mode administrateur : ne passe pas par la porte ZRTP. */
    fun placeVerificationCall(contact: Contact)
}

// ---------------------------------------------------------------------------
// Gestion de l'appareil (module admin/)
// ---------------------------------------------------------------------------

/** Verrous systeme de la camera et du micro (gestionnaire d'appareil). */
interface MediaGuard {
    val captureAllowed: StateFlow<Boolean>
    /** setCameraDisabled(true) et DISALLOW_UNMUTE_MICROPHONE. Etat par defaut. */
    fun blockCapture()
    /** Leve les deux verrous. Appele seulement apres l'appui de l'enfant et la porte ZRTP. */
    fun allowCapture()
}

interface KioskController {
    fun isDeviceOwner(): Boolean
    /** Applique toutes les regles du gestionnaire. Idempotent, appele a chaque demarrage. */
    fun applyPolicies()
    fun enterLockTask(activity: Activity)
    /** Sortie temporaire du kiosque (mode maintenance, code parent obligatoire). */
    fun enterMaintenance(activity: Activity)
    fun exitMaintenance(activity: Activity)
    /** Rapport lisible de l'etat (pour l'ecran administrateur et les tests). */
    fun integrityReport(): Map<String, Boolean>
}

// ---------------------------------------------------------------------------
// Voix (module ui/)
// ---------------------------------------------------------------------------

interface PromptPlayer {
    /** Joue l'annonce enregistree si elle existe, sinon la synthese vocale avec fallbackText. */
    fun play(path: String?, fallbackText: String, onDone: () -> Unit = {})
    fun stop()
}
