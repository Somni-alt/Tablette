package fr.tablette.appels.call

import fr.tablette.appels.core.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalNotificationsTest {

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
    private val maman = Contact(id = "maman", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432")
    private val contacts = listOf(papa, maman)

    private fun info(
        isCall: Boolean = true,
        isOngoing: Boolean = true,
        title: String? = "Papa",
        personUri: String? = null,
        hasAnswer: Boolean = false,
        hasDecline: Boolean = false,
        hasHangUp: Boolean = false,
        personName: String? = null,
        callType: Int = SignalNotifications.CALL_TYPE_UNKNOWN,
        isGroup: Boolean = false,
        personPhones: List<String> = emptyList(),
        hasCallStyle: Boolean = false,
        hasFullScreenIntent: Boolean = false,
    ) = SignalNotificationInfo(
        key = "0|org.thoughtcrime.securesms|1|null|10100",
        isCall = isCall,
        isOngoing = isOngoing,
        title = title,
        personUri = personUri,
        hasAnswer = hasAnswer,
        hasDecline = hasDecline,
        hasHangUp = hasHangUp,
        postTimeMs = 0L,
        personName = personName,
        callType = callType,
        isGroup = isGroup,
        personPhones = personPhones,
        hasCallStyle = hasCallStyle,
        hasFullScreenIntent = hasFullScreenIntent,
    )

    private val lookupUri = "content://com.android.contacts/contacts/lookup/abc/12"

    // --- classify ------------------------------------------------------------

    @Test
    fun incomingCallStyleIsRinging() {
        assertEquals(SignalCallKind.INCOMING_RINGING, SignalNotifications.classify(info(hasAnswer = true, hasDecline = true)))
        assertEquals(
            SignalCallKind.INCOMING_RINGING,
            SignalNotifications.classify(info(callType = SignalNotifications.CALL_TYPE_INCOMING)),
        )
    }

    @Test
    fun ongoingCallStyleIsOngoingCall() {
        assertEquals(SignalCallKind.ONGOING_CALL, SignalNotifications.classify(info(hasHangUp = true)))
        assertEquals(
            SignalCallKind.ONGOING_CALL,
            SignalNotifications.classify(info(callType = SignalNotifications.CALL_TYPE_ONGOING)),
        )
    }

    @Test
    fun answerWinsOverHangUp() {
        assertEquals(SignalCallKind.INCOMING_RINGING, SignalNotifications.classify(info(hasAnswer = true, hasHangUp = true)))
    }

    @Test
    fun messageOrCallWithoutActionsIsOther() {
        assertEquals(SignalCallKind.OTHER, SignalNotifications.classify(info(isCall = false, hasAnswer = true)))
        // Notification d'appel sans action ni type (par exemple "connexion...") : jamais un appel decroche.
        assertEquals(SignalCallKind.OTHER, SignalNotifications.classify(info(hasDecline = true)))
        assertEquals(SignalCallKind.OTHER, SignalNotifications.classify(info()))
    }

    @Test
    fun outgoingRingingWithoutTelecomIsAnOngoingCall() {
        // Notification permanente au nom du contact, sans categorie CALL ni CallStyle, action « Annuler l'appel ».
        assertEquals(
            SignalCallKind.ONGOING_CALL,
            SignalNotifications.classify(info(isCall = false, isOngoing = true, hasHangUp = true)),
        )
        // Pas permanente, ou sans action de raccrochage : rien.
        assertEquals(SignalCallKind.OTHER, SignalNotifications.classify(info(isCall = false, isOngoing = false, hasHangUp = true)))
        assertEquals(SignalCallKind.OTHER, SignalNotifications.classify(info(isCall = false, isOngoing = true)))
        // Une action « Répondre » sur une notification qui n'est pas un appel ne fait jamais sonner.
        assertEquals(
            SignalCallKind.OTHER,
            SignalNotifications.classify(info(isCall = false, isOngoing = true, hasAnswer = true, hasHangUp = true)),
        )
    }

    // --- isCallRelated -------------------------------------------------------

    @Test
    fun ongoingNotificationNamedAfterAContactKeepsTheCallAlive() {
        assertTrue(SignalNotifications.isCallRelated(info(isCall = false, isOngoing = true, title = "papa "), contacts))
    }

    @Test
    fun backgroundConnectionNotificationIsNotACall() {
        assertFalse(
            SignalNotifications.isCallRelated(
                info(isCall = false, isOngoing = true, title = "Connexion en arrière-plan activée"),
                contacts,
            ),
        )
        assertFalse(SignalNotifications.isCallRelated(info(isCall = false, isOngoing = false, title = null), contacts))
        assertTrue(SignalNotifications.isCallRelated(info(isCall = true, isOngoing = false, title = "Inconnu"), contacts))
    }

    // --- identifyCaller ------------------------------------------------------

    @Test
    fun telUriIdentifiesTheCaller() {
        assertEquals(papa, SignalNotifications.identifyCaller(info(title = null, personUri = "tel:+33612345678"), contacts))
        assertEquals(papa, SignalNotifications.identifyCaller(info(title = null, personUri = "tel:06 12 34 56 78"), contacts))
        assertEquals(maman, SignalNotifications.identifyCaller(info(title = "Papa", personUri = "tel:%2B33698765432"), contacts))
    }

    @Test
    fun unknownNumberIsNeverRescuedByTheName() {
        // Titre "Papa" mais numero inconnu : refuse.
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", personUri = "tel:+33700000000"), contacts))
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", personUri = "tel:not-a-number"), contacts))
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", personPhones = listOf("+33700000000")), contacts))
    }

    @Test
    fun systemContactNumbersIdentifyTheCaller() {
        // Notre contact et celui de Signal, fusionnes : le meme numero sous deux formes.
        val i = info(title = "Papa", personUri = lookupUri, personPhones = listOf("06 12 34 56 78", "+33612345678"))
        assertEquals(papa, SignalNotifications.identifyCaller(i, contacts))
    }

    @Test
    fun numbersMatchingTwoContactsAreAmbiguous() {
        val i = info(personPhones = listOf("+33612345678", "+33698765432"))
        assertNull(SignalNotifications.identifyCaller(i, contacts))
    }

    @Test
    fun mergedContactWithAForeignNumberIsRefused() {
        // Contact fusionne "Papa" avec un second numero (ancien numero, contact SIM) : l'appelant peut etre l'autre.
        val i = info(title = "Papa", personUri = lookupUri, personPhones = listOf("+33612345678", "+33700000000"))
        assertNull(SignalNotifications.identifyCaller(i, contacts))
        assertNull(SignalNotifications.identifyCaller(i, contacts, requirePhoneIdentity = false))
    }

    @Test
    fun unreadableNumberInTheMergedContactIsRefused() {
        val i = info(title = "Papa", personUri = lookupUri, personPhones = listOf("+33612345678", "12345"))
        assertNull(SignalNotifications.identifyCaller(i, contacts))
    }

    @Test
    fun telUriAndContactNumbersMustAgree() {
        val i = info(personUri = "tel:+33612345678", personPhones = listOf("+33698765432"))
        assertNull(SignalNotifications.identifyCaller(i, contacts))
    }

    @Test
    fun nameAloneIsRefusedByDefault() {
        assertTrue(SignalNotifications.REQUIRE_PHONE_IDENTITY)
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa"), contacts))
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", personName = "Papa"), contacts))
        // Contact systeme introuvable (uri perimee) : pas de numero, donc refuse.
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", personUri = lookupUri), contacts))
    }

    @Test
    fun nameMatchIgnoresCaseAndExtraSpaces() {
        assertEquals(papa, SignalNotifications.identifyCaller(info(title = "  PAPA "), contacts, requirePhoneIdentity = false))
        assertEquals(
            maman,
            SignalNotifications.identifyCaller(info(title = "Maman", personName = "maman"), contacts, requirePhoneIdentity = false),
        )
    }

    @Test
    fun nameMatchIsExactNotPartial() {
        for (title in listOf("Papa Noël", "Pap", null, "   ")) {
            assertNull(SignalNotifications.identifyCaller(info(title = title), contacts, requirePhoneIdentity = false))
        }
    }

    @Test
    fun titleAndPersonNameMustAgree() {
        assertNull(
            SignalNotifications.identifyCaller(info(title = "Papa", personName = "Maman"), contacts, requirePhoneIdentity = false),
        )
    }

    @Test
    fun duplicateNamesAreAmbiguous() {
        val twin = papa.copy(id = "papa2", phoneNumber = "+33611111111")
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa"), contacts + twin, requirePhoneIdentity = false))
    }

    // --- partyMismatch ---------------------------------------------------------

    @Test
    fun ongoingCallWithTheExpectedContactIsNotAMismatch() {
        // Sonnerie sortante sans Telecom : seulement le titre.
        assertFalse(SignalNotifications.partyMismatch(info(isCall = false, title = "Papa", hasHangUp = true), papa, contacts))
        // Appel etabli : Person avec le contact systeme.
        assertFalse(
            SignalNotifications.partyMismatch(info(personUri = lookupUri, personPhones = listOf("+33612345678")), papa, contacts),
        )
    }

    @Test
    fun ongoingCallWithSomeoneElseIsAMismatch() {
        assertTrue(SignalNotifications.partyMismatch(info(title = "Maman"), papa, contacts))
        assertTrue(SignalNotifications.partyMismatch(info(title = "Papa", isGroup = true), papa, contacts))
        assertTrue(SignalNotifications.partyMismatch(info(title = "Papa", personUri = "tel:+33700000000"), papa, contacts))
        assertTrue(SignalNotifications.partyMismatch(info(title = "Appel Signal"), papa, contacts))
        assertTrue(SignalNotifications.partyMismatch(info(title = null), papa, contacts))
    }

    // --- Reglages de Signal qui cassent les appels ---------------------------

    @Test
    fun hiddenNamesAreDetected() {
        assertTrue(SignalNotifications.namesHidden(info(title = "Appel Signal", personName = "Appel Signal")))
        assertTrue(SignalNotifications.namesHidden(info(title = "Signal call")))
        assertTrue(SignalNotifications.namesHidden(info(title = "Appel\u00A0Signal")))
        assertFalse(SignalNotifications.namesHidden(info(title = "Papa")))
        assertFalse(SignalNotifications.namesHidden(info(title = "Appel Signal", personUri = lookupUri)))
        assertFalse(SignalNotifications.namesHidden(info(isCall = false, title = "Appel Signal")))
        assertFalse(SignalNotifications.namesHidden(info(title = null)))
    }

    @Test
    fun backgroundRestrictedRingIsDetected() {
        assertTrue(SignalNotifications.looksBackgroundRestricted(info(hasFullScreenIntent = true)))
        // Sonnerie normale (CallStyle, type, actions) : pas de restriction.
        assertFalse(
            SignalNotifications.looksBackgroundRestricted(
                info(
                    hasFullScreenIntent = true, hasCallStyle = true, hasAnswer = true, hasDecline = true,
                    callType = SignalNotifications.CALL_TYPE_INCOMING,
                ),
            ),
        )
        assertFalse(SignalNotifications.looksBackgroundRestricted(info(hasFullScreenIntent = false)))
        assertFalse(SignalNotifications.looksBackgroundRestricted(info(isCall = false, hasFullScreenIntent = true)))
    }

    // --- Ecran d'appel de Signal ---------------------------------------------

    @Test
    fun onlySignalsCallScreenIsAllowedDuringACall() {
        assertTrue(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.components.webrtc.v2.CallActivity"))
        assertTrue(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.WebRtcCallActivity"))
        assertTrue(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.webrtc.VoiceCallShare"))
        assertFalse(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.MainActivity"))
        assertFalse(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.conversation.v2.ConversationActivity"))
        assertFalse(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.calls.new.NewCallActivity"))
        assertFalse(
            SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.components.settings.app.AppSettingsActivity"),
        )
        assertFalse(SignalNotifications.isCallScreenActivity("org.thoughtcrime.securesms.webrtc."))
        assertFalse(SignalNotifications.isCallScreenActivity(null))
        assertFalse(SignalNotifications.isCallScreenActivity(""))
    }

    @Test
    fun groupCallIsNeverIdentified() {
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa", isGroup = true), contacts))
        assertNull(SignalNotifications.identifyCaller(info(personUri = "tel:+33612345678", isGroup = true), contacts))
    }

    @Test
    fun phoneIdentityCanBeRequired() {
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa"), contacts, requirePhoneIdentity = true))
        assertEquals(
            papa,
            SignalNotifications.identifyCaller(info(personUri = "tel:+33612345678"), contacts, requirePhoneIdentity = true),
        )
    }

    @Test
    fun noApprovedContactNoCaller() {
        assertNull(SignalNotifications.identifyCaller(info(title = "Papa"), emptyList()))
    }

    // --- Helpers -------------------------------------------------------------

    @Test
    fun telUriParsing() {
        assertEquals("+33612345678", SignalNotifications.phoneFromTelUri("tel:+33612345678"))
        assertEquals("+33612345678", SignalNotifications.phoneFromTelUri("TEL:+33612345678;phone-context=x"))
        assertNull(SignalNotifications.phoneFromTelUri("content://com.android.contacts/contacts/1"))
        assertNull(SignalNotifications.phoneFromTelUri(null))
    }

    @Test
    fun groupWordsAreDetected() {
        assertTrue(SignalNotifications.looksLikeGroup("Appel de groupe Signal entrant"))
        assertTrue(SignalNotifications.looksLikeGroup("Incoming Signal group call"))
        assertFalse(SignalNotifications.looksLikeGroup("Appel vidéo Signal entrant"))
        assertFalse(SignalNotifications.looksLikeGroup("Regroupement"))
        assertFalse(SignalNotifications.looksLikeGroup(null))
    }

    @Test
    fun actionRolesFromTitles() {
        assertEquals(CallActionRole.ANSWER, SignalNotifications.actionRole("Répondre"))
        assertEquals(CallActionRole.ANSWER, SignalNotifications.actionRole("Answer"))
        assertEquals(CallActionRole.DECLINE, SignalNotifications.actionRole("Refuser"))
        assertEquals(CallActionRole.DECLINE, SignalNotifications.actionRole("Decline"))
        assertEquals(CallActionRole.HANG_UP, SignalNotifications.actionRole("Raccrocher"))
        assertEquals(CallActionRole.HANG_UP, SignalNotifications.actionRole("Hang up"))
        // Sonnerie sortante sans Telecom (apostrophe droite ou typographique).
        assertEquals(CallActionRole.HANG_UP, SignalNotifications.actionRole("Annuler l'appel"))
        assertEquals(CallActionRole.HANG_UP, SignalNotifications.actionRole("Annuler l\u2019appel"))
        assertEquals(CallActionRole.HANG_UP, SignalNotifications.actionRole("Cancel call"))
        assertNull(SignalNotifications.actionRole("Annuler"))
        assertNull(SignalNotifications.actionRole("Marquer comme lu"))
        assertNull(SignalNotifications.actionRole(null))
    }
}
