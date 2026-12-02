package fr.tablette.appels.core

import android.app.Activity
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/*
 * Contrats partages entre les modules (version Signal). Chaque module implemente ses interfaces
 * dans son propre paquet ; AppGraph (core/AppGraph.kt) les assemble au demarrage.
 * Ne pas modifier ces signatures sans mettre a jour tous les modules.
 *
 * Principe : l'application officielle Signal (org.thoughtcrime.securesms) transporte les appels,
 * cachee derriere nos ecrans. Notre application decide qui peut appeler, quand, et n'ouvre la
 * camera et le micro (verrous systeme du gestionnaire d'appareil) qu'apres l'appui de l'enfant.
 */

/** Paquet de l'application Signal officielle. */
const val SIGNAL_PACKAGE = "org.thoughtcrime.securesms"

// ---------------------------------------------------------------------------
// Donnees
// ---------------------------------------------------------------------------

/** Un contact approuve. Son numero de telephone (format E.164) est la cle de la liste blanche. */
@Serializable
data class Contact(
    val id: String,
    /** Nom ecrit dans le carnet d'adresses de la tablette (donc affiche par Signal), par exemple "Papa". */
    val displayName: String,
    /** Mot affiche en gros sous la photo, par exemple "PAPA". */
    val label: String,
    /** Numero normalise E.164, par exemple "+33612345678" (voir PhoneNumbers.normalize). */
    val phoneNumber: String,
    val photoPath: String? = null,
    /** Annonce enregistree : "Tu veux appeler Papa ?" */
    val promptConfirmPath: String? = null,
    /** Annonce enregistree : "Papa t'appelle !" */
    val promptIncomingPath: String? = null,
    /** Ce contact a le droit d'appeler la tablette. */
    val canCallChild: Boolean = true,
    /** L'enfant a le droit d'appeler ce contact. */
    val childCanCall: Boolean = true,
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
    /** Duree maximale de notre ecran d'appel entrant avant refus automatique. */
    val ringTimeoutSeconds: Int = 45,
    val textMode: TextMode = TextMode.UPPERCASE,
)

enum class CallDirection { CHILD_TO_CONTACT, CONTACT_TO_CHILD }

enum class CallOutcome {
    /** Appel termine normalement (Signal ne dit pas toujours s'il y a eu reponse). */
    COMPLETED,
    NO_ANSWER,
    DECLINED,
    BUSY,
    DENIED_BY_RULES,
    CANCELLED,
    /** Signal absent, non inscrit, ou ligne de contact Signal introuvable. */
    SIGNAL_UNAVAILABLE,
    /** Duree maximale atteinte : raccrochage force. */
    TIME_LIMIT,
}

@Serializable
data class CallLogEntry(
    val atEpochMs: Long,
    val contactId: String?,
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
    /** Recherche par numero normalise (voir PhoneNumbers.normalize). */
    fun findByPhone(phoneNumber: String): Contact?
    /** Recherche exacte par nom (sans tenir compte de la casse ni des espaces en trop). */
    fun findByDisplayName(name: String): Contact?
    fun findById(id: String): Contact?
    fun upsert(contact: Contact)
    fun remove(id: String)
}

interface SettingsRepository {
    val settings: StateFlow<Settings>
    fun update(transform: (Settings) -> Settings)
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
    /** Decision pour un appel entrant. Un appelant non reconnu (null) est toujours refuse. */
    fun canReceive(caller: Contact?, nowMs: Long, busy: Boolean): RuleDecision
    fun recordAttempt(contactId: String, nowMs: Long)
    fun isInCallHours(nowMs: Long): Boolean
    fun isPaused(nowMs: Long): Boolean
}

// ---------------------------------------------------------------------------
// Appels via Signal (module call/)
// ---------------------------------------------------------------------------

/** Etat de Signal sur la tablette, pour l'ecran administrateur et les ecrans de l'enfant. */
data class SignalStatus(
    val installed: Boolean = false,
    val versionName: String? = null,
    /** Age de la version installee en jours (Signal expire une version apres 90 jours au plus). */
    val buildAgeDays: Int? = null,
    /** Notre ecouteur de notifications est autorise (indispensable pour les appels entrants). */
    val notificationAccess: Boolean = false,
    /** Notre application peut revenir au premier plan apres un appel (autorisation de superposition). */
    val canReturnToForeground: Boolean = false,
    /** Notre application peut lancer un appel Signal (permission CALL_PHONE). */
    val canPlaceCalls: Boolean = false,
    /** Pour chaque contact (id), Signal a cree sa ligne "appel video" dans le carnet d'adresses. */
    val videoCallRowFound: Map<String, Boolean> = emptyMap(),
    /** Derniere erreur lisible (francais), ou null. */
    val lastError: String? = null,
) {
    /**
     * La tablette peut appeler et etre appelee. Sans retour possible au premier plan, l'enfant
     * resterait coince dans Signal apres l'appel : la tablette n'est pas prete.
     */
    val ready: Boolean get() = installed && notificationAccess && canPlaceCalls && canReturnToForeground
}

sealed interface CallUiState {
    data object Idle : CallUiState
    /** L'enfant a confirme : Signal lance l'appel. */
    data class Outgoing(val contact: Contact) : CallUiState
    /** Un contact appelle : notre ecran sonne, rien n'est decroche. */
    data class Incoming(val contact: Contact) : CallUiState
    /** Appel en cours dans l'ecran de Signal ; camera et micro ouverts. */
    data class InCall(val contact: Contact, val startedAtEpochMs: Long) : CallUiState
    data class Ended(val contact: Contact?, val outcome: CallOutcome) : CallUiState
}

interface CallEngine {
    val state: StateFlow<CallUiState>
    val signal: StateFlow<SignalStatus>
    /** Demarre la surveillance (notifications de Signal, etat, mises a jour). Idempotent. */
    fun start()
    fun stop()
    /** Appele uniquement depuis un appui de l'enfant sur le bouton vert. */
    fun placeCall(contact: Contact)
    /** Appele uniquement depuis un appui de l'enfant sur le bouton vert. */
    fun answer()
    fun decline()
    fun hangUp()
    /** Ecrit les contacts approuves dans le carnet d'adresses local pour que Signal les trouve. */
    fun syncContacts()
    /** Recalcule SignalStatus (apres un changement de reglage dans le mode administrateur). */
    fun refreshStatus()
}

// ---------------------------------------------------------------------------
// Gestion de l'appareil (module admin/)
// ---------------------------------------------------------------------------

/** Verrous systeme de la camera et du micro (gestionnaire d'appareil). Ils valent aussi pour Signal. */
interface MediaGuard {
    val captureAllowed: StateFlow<Boolean>
    /** setCameraDisabled(true) et DISALLOW_UNMUTE_MICROPHONE. Etat par defaut. */
    fun blockCapture()
    /** Leve les deux verrous. Appele seulement apres l'appui de l'enfant sur le bouton vert. */
    fun allowCapture()
}

interface KioskController {
    fun isDeviceOwner(): Boolean
    /** Applique toutes les regles du gestionnaire. Idempotent, appele a chaque demarrage. */
    fun applyPolicies()
    fun enterLockTask(activity: Activity)
    /** Sortie temporaire du kiosque (mode maintenance, code parent obligatoire). */
    fun enterMaintenance(activity: Activity)
    /**
     * Mode inscription Signal (code parent obligatoire, limite dans le temps) : sortie du kiosque,
     * SMS et appels telephoniques entrants temporairement autorises pour recevoir le code de
     * verification de Signal, puis ouverture de Signal.
     */
    fun enterSignalSetup(activity: Activity)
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
