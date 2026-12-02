package fr.tablette.appels.call

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.service.notification.StatusBarNotification
import android.util.Log
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.PhoneNumbers
import java.text.Normalizer
import java.util.Locale

/*
 * Signal notifications: pure model and parsing (unit-tested), plus a thin Android adapter at the
 * bottom of this file. Only call notifications (and ongoing ones) are read. The title and text of a
 * message notification are never read: the listener cancels it without looking at it.
 */

/** What we need to know about one Signal notification. Never logged as a whole. */
data class SignalNotificationInfo(
    val key: String,
    /** Category CALL, CallStyle template, CallStyle call type or CallStyle intents. */
    val isCall: Boolean,
    /** FLAG_ONGOING_EVENT or FLAG_FOREGROUND_SERVICE. */
    val isOngoing: Boolean,
    /** android.title (caller or group name). Read only for call or ongoing notifications. */
    val title: String?,
    /** Uri of EXTRA_CALL_PERSON: "tel:+33...", a contacts lookup uri, or null. */
    val personUri: String?,
    val hasAnswer: Boolean,
    val hasDecline: Boolean,
    val hasHangUp: Boolean,
    val postTimeMs: Long,
    /** Name of EXTRA_CALL_PERSON. */
    val personName: String? = null,
    /** Notification.EXTRA_CALL_TYPE (CallStyle), 0 = unknown. */
    val callType: Int = SignalNotifications.CALL_TYPE_UNKNOWN,
    /** Group call (or group conversation): never allowed. */
    val isGroup: Boolean = false,
    /** Phone numbers of the system contact behind a content:// personUri (resolved by the adapter). */
    val personPhones: List<String> = emptyList(),
    /** The notification uses the platform CallStyle template. */
    val hasCallStyle: Boolean = false,
    /** The notification has a fullScreenIntent (Signal's own incoming-call screen). */
    val hasFullScreenIntent: Boolean = false,
)

enum class SignalCallKind { INCOMING_RINGING, ONGOING_CALL, OTHER }

/** Role of a notification action, guessed from its title (fallback when CallStyle extras are missing). */
enum class CallActionRole { ANSWER, DECLINE, HANG_UP }

object SignalNotifications {

    // Valeurs de Notification.CallStyle.CALL_TYPE_* (copiees : ce fichier reste testable sans Android).
    const val CALL_TYPE_UNKNOWN = 0
    const val CALL_TYPE_INCOMING = 1
    const val CALL_TYPE_ONGOING = 2
    const val CALL_TYPE_SCREENING = 3

    /**
     * true: a caller is recognised only by a phone number (tel: uri or system contact behind the
     * Person uri), never by the displayed name. Signal puts the contact's lookup uri in the call
     * Person for every address-book contact (our approved contacts are written to the address book
     * and Signal holds the contacts permission), so a name-only caller is never an approved one:
     * it can only be a renamed profile or a group named like a parent. Fails closed: if Signal
     * hides names (Notifications > Afficher : « Ni nom ni message »), every call is refused.
     */
    const val REQUIRE_PHONE_IDENTITY = true

    /** Title and Person name used by Signal when its notifications hide the caller's name. */
    private val HIDDEN_NAME_TITLES = setOf("appel signal", "signal call")

    fun classify(info: SignalNotificationInfo): SignalCallKind = when {
        info.isCall && (info.callType == CALL_TYPE_INCOMING || info.hasAnswer) -> SignalCallKind.INCOMING_RINGING
        info.isCall && (info.callType == CALL_TYPE_ONGOING || info.hasHangUp) -> SignalCallKind.ONGOING_CALL
        // Sonnerie sortante de Signal sans Telecom : ni categorie CALL ni CallStyle, seulement une
        // notification permanente au nom du contact avec l'action « Annuler l'appel ». Le moteur ne
        // classe que les notifications liees a un appel (voir isCallRelated).
        !info.isCall && info.isOngoing && info.hasHangUp && !info.hasAnswer -> SignalCallKind.ONGOING_CALL
        else -> SignalCallKind.OTHER
    }

    /**
     * True if this notification shows that a Signal call exists: a call notification, or an ongoing
     * notification titled with an approved contact's name (Signal's "connecting" notification after
     * answering has no CallStyle). Used to detect the end of a call (all of them gone).
     */
    fun isCallRelated(info: SignalNotificationInfo, contacts: List<Contact>): Boolean =
        info.isCall || (info.isOngoing && matchByName(listOfNotNull(info.title, info.personName), contacts) != null)

    /**
     * The approved contact who is calling, or null (unknown, group call or ambiguous).
     *
     * 1. Group call: null.
     * 2. A phone number is known (tel: uri, or numbers of the system contact behind the Person
     *    uri): every number must be readable and they must all be the SAME number, held by exactly
     *    one approved contact. A merged address-book contact with a second number (a parent's old
     *    number, a SIM contact with the same name) is refused: the caller may be that other number.
     *    No fallback on the name.
     * 3. Otherwise (and only if [requirePhoneIdentity] is false): exact name match on the title
     *    and the Person name, which must agree, and exactly one approved contact with that name.
     */
    fun identifyCaller(
        info: SignalNotificationInfo,
        contacts: List<Contact>,
        requirePhoneIdentity: Boolean = REQUIRE_PHONE_IDENTITY,
    ): Contact? {
        if (info.isGroup) return null
        val telUri = info.personUri?.trim()?.startsWith("tel:", ignoreCase = true) == true
        if (telUri || info.personPhones.isNotEmpty()) {
            val raw = buildList {
                if (telUri) add(phoneFromTelUri(info.personUri))
                info.personPhones.mapTo(this) { PhoneNumbers.normalize(it) }
            }
            // Un numero illisible, ou plusieurs numeros differents : identite inconnue.
            if (raw.any { it == null }) return null
            val phone = raw.filterNotNull().distinct().singleOrNull() ?: return null
            return contacts.filter { PhoneNumbers.normalize(it.phoneNumber) == phone }
                .distinctBy { it.id }
                .singleOrNull()
        }
        if (requirePhoneIdentity) return null
        return matchByName(listOfNotNull(info.title, info.personName), contacts)
    }

    /**
     * True when a Signal call notification (ongoing call, outgoing ringing) does not show [expected]:
     * a group, another number, another name. Used while our call is active: a call with someone
     * else is hung up. The name is enough here (Signal's outgoing notification has no Person).
     */
    fun partyMismatch(info: SignalNotificationInfo, expected: Contact, contacts: List<Contact>): Boolean =
        identifyCaller(info, contacts, requirePhoneIdentity = false)?.id != expected.id

    /**
     * Signal hides the caller's name (Notifications > Afficher : « Ni nom ni message »): title and
     * Person read "Appel Signal" and no uri. Every incoming call is then refused (fails closed).
     */
    fun namesHidden(info: SignalNotificationInfo): Boolean {
        if (!info.isCall || info.personUri != null) return false
        val names = listOfNotNull(info.title, info.personName).map(::normalizeLooseName).filter { it.isNotEmpty() }
        return names.isNotEmpty() && names.all { it in HIDDEN_NAME_TITLES }
    }

    /**
     * Signal is background-restricted (battery "Restreinte"): its incoming ring is a bare call
     * notification with a full-screen intent, without CallStyle, call type or actions. Our screen
     * cannot ring, nor decline anything, in that case.
     */
    fun looksBackgroundRestricted(info: SignalNotificationInfo): Boolean =
        info.isCall && !info.hasCallStyle && info.callType == CALL_TYPE_UNKNOWN && info.hasFullScreenIntent &&
            !info.hasAnswer && !info.hasDecline && !info.hasHangUp

    /**
     * Activity of Signal allowed in front during a call: its call screen (and the trampoline that
     * starts a call). Anything else (conversation, chat list, settings) is an escape from the call.
     */
    fun isCallScreenActivity(className: String?): Boolean {
        val c = className?.trim().orEmpty()
        if (c.isEmpty()) return false
        return c == LEGACY_CALL_ACTIVITY ||
            CALL_SCREEN_PACKAGES.any { c.startsWith(it) && c.length > it.length && !c.substring(it.length).contains('.') }
    }

    private const val LEGACY_CALL_ACTIVITY = "org.thoughtcrime.securesms.WebRtcCallActivity"
    // Paquets de l'ecran d'appel de Signal (v2.CallActivity, VoiceCallShare...) : classes directes seulement.
    private val CALL_SCREEN_PACKAGES = listOf(
        "org.thoughtcrime.securesms.components.webrtc.v2.",
        "org.thoughtcrime.securesms.components.webrtc.",
        "org.thoughtcrime.securesms.webrtc.",
    )

    /** Normalised number of a "tel:" uri, or null. */
    fun phoneFromTelUri(uri: String?): String? {
        val u = uri?.trim() ?: return null
        if (!u.startsWith("tel:", ignoreCase = true)) return null
        val number = decodePercent(u.substring(4)).substringBefore(';')
        return PhoneNumbers.normalize(number)
    }

    /** Same rule as ContactRepository.findByDisplayName: case and extra spaces ignored. */
    fun normalizeName(name: String?): String =
        name.orEmpty().trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    /** Text of a call notification announcing a group call ("Appel de groupe", "group call"). */
    fun looksLikeGroup(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val plain = stripAccents(text).lowercase(Locale.ROOT)
        return Regex("\\bgroupe?s?\\b").containsMatchIn(plain)
    }

    /** Role of a CallStyle action from its title (French or English), or null. */
    fun actionRole(title: String?): CallActionRole? {
        if (title.isNullOrBlank()) return null
        val t = stripAccents(title).lowercase(Locale.ROOT).trim().replace(Regex("[\u2018\u2019\u02BC]"), "'")
        return when {
            HANG_UP_WORDS.any { t.contains(it) } -> CallActionRole.HANG_UP
            DECLINE_WORDS.any { t.contains(it) } -> CallActionRole.DECLINE
            ANSWER_WORDS.any { t.contains(it) } -> CallActionRole.ANSWER
            else -> null
        }
    }

    private val ANSWER_WORDS = listOf("repondre", "answer", "accepter", "accept", "decrocher")
    private val DECLINE_WORDS = listOf("refuser", "decline", "rejeter", "reject", "ignorer")
    private val HANG_UP_WORDS = listOf(
        "raccrocher", "hang up", "hang-up", "terminer", "end call", "fin de l'appel",
        // Sonnerie sortante sans Telecom : action « Annuler l'appel » / "Cancel call".
        "annuler l'appel", "cancel call",
    )

    /** One approved contact whose name equals every given name (after normalisation), or null. */
    private fun matchByName(names: List<String>, contacts: List<Contact>): Contact? {
        val wanted = names.map(::normalizeName).filter { it.isNotEmpty() }.distinct()
        if (wanted.size != 1) return null // aucun nom, ou titre et personne en desaccord
        return contacts.filter { normalizeName(it.displayName) == wanted[0] }
            .distinctBy { it.id }
            .singleOrNull()
    }

    /** normalizeName, plus non-breaking spaces (French typography). */
    private fun normalizeLooseName(name: String): String =
        normalizeName(name.replace('\u00A0', ' ').replace('\u202F', ' '))

    private fun stripAccents(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    /** Minimal %XX decoding for tel: uris ("%2B33..." -> "+33..."). */
    private fun decodePercent(s: String): String {
        if (!s.contains('%')) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val code = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }
}

// ---------------------------------------------------------------------------
// Android adapter (not unit-tested: thin, defensive, no logic beyond extraction)
// ---------------------------------------------------------------------------

/** PendingIntents of one Signal call notification, kept by the engine per notification key. */
class SignalCallIntents(
    val answer: PendingIntent? = null,
    val decline: PendingIntent? = null,
    val hangUp: PendingIntent? = null,
    val fullScreen: PendingIntent? = null,
    val content: PendingIntent? = null,
)

object SignalNotificationAdapter {

    private const val TAG = "Tablette/SignalNotif"
    private const val CALL_STYLE_TEMPLATE = "android.app.Notification\$CallStyle"

    /**
     * Call notification or ongoing one: must be kept and given to the engine. Anything else from
     * Signal (messages, missed calls) is cancelled by the listener without reading its content.
     */
    fun mustKeep(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        return isOngoing(sbn, n) || isCallStructural(n)
    }

    fun toInfo(context: Context, sbn: StatusBarNotification): SignalNotificationInfo {
        val n = sbn.notification
        val ongoing = n != null && isOngoing(sbn, n)
        val isCall = n != null && isCallStructural(n)
        if (n == null || (!isCall && !ongoing)) {
            // Notification de message : rien n'est lu.
            return SignalNotificationInfo(
                key = sbn.key, isCall = false, isOngoing = false, title = null, personUri = null,
                hasAnswer = false, hasDecline = false, hasHangUp = false, postTimeMs = sbn.postTime,
            )
        }
        val extras = n.extras
        val intents = intents(sbn)
        val person = safe { extras?.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java) }
        val personUri = safe { person?.uri }
        val text = if (isCall) safe { extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() } else null
        val isGroup = safe { extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) } == true ||
            (isCall && SignalNotifications.looksLikeGroup(text))
        return SignalNotificationInfo(
            key = sbn.key,
            isCall = isCall,
            isOngoing = ongoing,
            title = safe { extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() },
            personUri = personUri,
            hasAnswer = intents.answer != null,
            hasDecline = intents.decline != null,
            hasHangUp = intents.hangUp != null,
            postTimeMs = sbn.postTime,
            personName = safe { person?.name?.toString() },
            callType = safe { extras?.getInt(Notification.EXTRA_CALL_TYPE, 0) } ?: 0,
            isGroup = isGroup,
            personPhones = resolvePersonPhones(context, personUri),
            hasCallStyle = safe { extras?.getString(Notification.EXTRA_TEMPLATE) } == CALL_STYLE_TEMPLATE,
            hasFullScreenIntent = n.fullScreenIntent != null,
        )
    }

    /**
     * CallStyle intents from the extras, then from the actions (titles) of a call notification or
     * of an ongoing one (Signal's outgoing ringing without Telecom has only an "Annuler l'appel"
     * action). The engine keeps them only for call-related notifications.
     */
    fun intents(sbn: StatusBarNotification): SignalCallIntents {
        val n = sbn.notification ?: return SignalCallIntents()
        val extras: Bundle? = n.extras
        var answer = safe { extras?.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java) }
        var decline = safe { extras?.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java) }
        var hangUp = safe { extras?.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java) }
        if (n.category == Notification.CATEGORY_CALL || isOngoing(sbn, n)) {
            for (action in n.actions.orEmpty()) {
                val pi = action.actionIntent ?: continue
                when (SignalNotifications.actionRole(action.title?.toString())) {
                    CallActionRole.ANSWER -> if (answer == null) answer = pi
                    CallActionRole.DECLINE -> if (decline == null) decline = pi
                    CallActionRole.HANG_UP -> if (hangUp == null) hangUp = pi
                    null -> Unit
                }
            }
        }
        return SignalCallIntents(answer, decline, hangUp, n.fullScreenIntent, n.contentIntent)
    }

    private fun isOngoing(sbn: StatusBarNotification, n: Notification): Boolean =
        sbn.isOngoing || (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0

    private fun isCallStructural(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_CALL) return true
        val extras = n.extras ?: return false
        if (safe { extras.getString(Notification.EXTRA_TEMPLATE) } == CALL_STYLE_TEMPLATE) return true
        if ((safe { extras.getInt(Notification.EXTRA_CALL_TYPE, 0) } ?: 0) != 0) return true
        return safe {
            extras.containsKey(Notification.EXTRA_ANSWER_INTENT) ||
                extras.containsKey(Notification.EXTRA_DECLINE_INTENT) ||
                extras.containsKey(Notification.EXTRA_HANG_UP_INTENT)
        } == true
    }

    /**
     * Phone numbers of the system contact behind a "content://com.android.contacts/..." uri
     * (Signal puts the lookup uri of a system contact in the call Person). Empty on any problem.
     */
    private fun resolvePersonPhones(context: Context, personUri: String?): List<String> {
        if (personUri == null || !personUri.startsWith("content://${ContactsContract.AUTHORITY}/")) return emptyList()
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        return try {
            val resolver = context.contentResolver
            // Uri perimee (contact supprime ou fusionne autrement) : pas de repli sur l'id qu'elle
            // contient, il peut designer un autre contact aujourd'hui.
            val contactUri = ContactsContract.Contacts.lookupContact(resolver, Uri.parse(personUri))
                ?: return emptyList()
            val contactId = ContentUris.parseId(contactUri)
            if (contactId <= 0) return emptyList()
            val phones = mutableListOf<String>()
            resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { c ->
                while (c.moveToNext()) c.getString(0)?.let(phones::add)
            }
            phones
        } catch (e: Exception) {
            Log.w(TAG, "Cannot resolve the caller's system contact")
            emptyList()
        }
    }

    /** Extras of another app can fail to unparcel: never crash on them. */
    private inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    }
}
