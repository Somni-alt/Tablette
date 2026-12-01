package fr.tablette.appels.call

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZrtpGateTest {

    private val timeout = 10_000L

    private fun input(
        isZrtp: Boolean = true,
        sasVerified: Boolean = true,
        cacheMismatch: Boolean = false,
        elapsedMs: Long = 1_000L,
        timeoutMs: Long = timeout,
        isVerificationCall: Boolean = false,
        contactAllowed: Boolean = true,
        contactVerified: Boolean = true,
        sasChanged: Boolean = false,
    ) = GateInput(
        isZrtp, sasVerified, cacheMismatch, elapsedMs, timeoutMs, isVerificationCall,
        contactAllowed, contactVerified, sasChanged,
    )

    private fun decide(i: GateInput) = ZrtpGate.decide(i)

    // --- Appels normaux --------------------------------------------------

    @Test
    fun normalCall_zrtpAndVerified_opens() {
        assertEquals(GateDecision.OPEN, decide(input()))
    }

    @Test
    fun normalCall_staysOpenAfterTimeoutWhileConditionsHold() {
        // La duree depuis le decroche ne referme pas une porte valide.
        assertEquals(GateDecision.OPEN, decide(input(elapsedMs = 15 * 60_000L)))
    }

    @Test
    fun normalCall_cacheMismatch_rejectsImmediately() {
        assertEquals(GateDecision.REJECT, decide(input(cacheMismatch = true, elapsedMs = 0)))
    }

    @Test
    fun normalCall_cacheMismatch_rejectsEvenIfVerified() {
        assertEquals(GateDecision.REJECT, decide(input(sasVerified = true, cacheMismatch = true)))
    }

    @Test
    fun normalCall_zrtpNotVerified_waitsBeforeTimeout() {
        assertEquals(GateDecision.WAIT, decide(input(sasVerified = false, elapsedMs = 9_999L)))
    }

    @Test
    fun normalCall_zrtpNotVerified_rejectsAtTimeout() {
        assertEquals(GateDecision.REJECT, decide(input(sasVerified = false, elapsedMs = timeout)))
    }

    @Test
    fun normalCall_zrtpNotVerified_rejectsAfterTimeout() {
        assertEquals(GateDecision.REJECT, decide(input(sasVerified = false, elapsedMs = timeout + 1)))
    }

    @Test
    fun normalCall_notZrtp_neverOpensEvenWithVerifiedFlag() {
        // Un drapeau "verifie" sans ZRTP effectif (SDES, clair) ne suffit jamais.
        assertEquals(GateDecision.WAIT, decide(input(isZrtp = false, sasVerified = true, elapsedMs = 0)))
        assertEquals(GateDecision.REJECT, decide(input(isZrtp = false, sasVerified = true, elapsedMs = timeout)))
    }

    @Test
    fun normalCall_nothingYet_waitsThenRejects() {
        assertEquals(GateDecision.WAIT, decide(input(isZrtp = false, sasVerified = false, elapsedMs = 0)))
        assertEquals(GateDecision.REJECT, decide(input(isZrtp = false, sasVerified = false, elapsedMs = timeout)))
    }

    @Test
    fun normalCall_zeroTimeout_rejectsUnlessOpen() {
        assertEquals(GateDecision.REJECT, decide(input(sasVerified = false, elapsedMs = 0, timeoutMs = 0)))
        assertEquals(GateDecision.OPEN, decide(input(elapsedMs = 0, timeoutMs = 0)))
    }

    // --- Appels de verification -----------------------------------------

    @Test
    fun verificationCall_neverOpens_evenWhenVerified() {
        assertEquals(GateDecision.WAIT, decide(input(isVerificationCall = true)))
    }

    @Test
    fun verificationCall_waitsForAdminWhileZrtpIsUp() {
        assertEquals(GateDecision.WAIT, decide(input(sasVerified = false, isVerificationCall = true)))
        assertEquals(
            GateDecision.WAIT,
            decide(input(sasVerified = false, elapsedMs = 10 * 60_000L, isVerificationCall = true)),
        )
    }

    @Test
    fun verificationCall_cacheMismatch_waitsForInPersonCeremony() {
        assertEquals(GateDecision.WAIT, decide(input(cacheMismatch = true, isVerificationCall = true)))
    }

    @Test
    fun verificationCall_withoutZrtp_waitsThenRejectsAtTimeout() {
        assertEquals(
            GateDecision.WAIT,
            decide(input(isZrtp = false, sasVerified = false, elapsedMs = 0, isVerificationCall = true)),
        )
        assertEquals(
            GateDecision.REJECT,
            decide(input(isZrtp = false, sasVerified = false, elapsedMs = timeout, isVerificationCall = true)),
        )
    }

    @Test
    fun verificationCall_neverReturnsOpen_exhaustive() {
        for (zrtp in listOf(true, false)) for (sas in listOf(true, false)) for (mismatch in listOf(true, false)) {
            for (elapsed in listOf(0L, timeout - 1, timeout, timeout * 100)) {
                val decision = decide(input(zrtp, sas, mismatch, elapsed, timeout, isVerificationCall = true))
                assertTrue("verification call opened: $zrtp $sas $mismatch $elapsed", decision != GateDecision.OPEN)
            }
        }
    }

    // --- Contact relu a chaque evaluation (constat 1) ------------------------

    @Test
    fun normalCall_contactNoLongerVerified_rejectsEvenIfZrtpCacheSaysVerified() {
        assertEquals(GateDecision.REJECT, decide(input(contactVerified = false)))
        assertEquals(GateDecision.REJECT, decide(input(contactVerified = false, elapsedMs = 0)))
    }

    @Test
    fun normalCall_contactRemovedOrRightLost_rejects() {
        assertEquals(GateDecision.REJECT, decide(input(contactAllowed = false)))
        assertEquals(GateDecision.REJECT, decide(input(contactAllowed = false, elapsedMs = 0)))
    }

    @Test
    fun verificationCall_contactRemoved_rejects() {
        assertEquals(GateDecision.REJECT, decide(input(contactAllowed = false, isVerificationCall = true)))
    }

    @Test
    fun verificationCall_unverifiedContact_waitsForTheCeremony() {
        // La ceremonie sert justement a verifier un contact qui ne l'est pas encore.
        assertEquals(GateDecision.WAIT, decide(input(contactVerified = false, isVerificationCall = true)))
    }

    @Test
    fun normalCall_sasChangedSinceOpening_rejects() {
        assertEquals(GateDecision.REJECT, decide(input(sasChanged = true)))
    }

    @Test
    fun normalCall_opensOnlyWhenEveryConditionHolds_exhaustive() {
        val bools = listOf(true, false)
        for (zrtp in bools) for (sas in bools) for (mismatch in bools) for (allowed in bools) for (verified in bools) {
            for (changed in bools) {
                val decision = decide(
                    GateInput(zrtp, sas, mismatch, 1_000L, timeout, false, allowed, verified, changed),
                )
                val shouldOpen = zrtp && sas && !mismatch && allowed && verified && !changed
                assertEquals(
                    "zrtp=$zrtp sas=$sas mismatch=$mismatch allowed=$allowed verified=$verified changed=$changed",
                    shouldOpen,
                    decision == GateDecision.OPEN,
                )
            }
        }
    }

    // --- ContactCheck ----------------------------------------------------

    private val papa = Contact(
        id = "p",
        displayName = "Papa",
        label = "PAPA",
        sipAddress = "sip:papa@sip.linphone.org",
        canCallChild = true,
        childCanCall = true,
    )

    @Test
    fun contactCheck_sameAddressAndRight_isAllowed() {
        assertTrue(ContactCheck.stillAllowed(papa, papa.sipAddress, CallDirection.CONTACT_TO_CHILD, false))
        assertTrue(ContactCheck.stillAllowed(papa, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, false))
    }

    @Test
    fun contactCheck_removedContactOrUnknownAddress_isRefused() {
        assertFalse(ContactCheck.stillAllowed(null, papa.sipAddress, CallDirection.CONTACT_TO_CHILD, false))
        assertFalse(ContactCheck.stillAllowed(papa, null, CallDirection.CONTACT_TO_CHILD, false))
        assertFalse(ContactCheck.stillAllowed(null, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, true))
    }

    @Test
    fun contactCheck_addressChanged_isRefused() {
        val moved = papa.copy(sipAddress = "sip:papa2@sip.linphone.org")
        assertFalse(ContactCheck.stillAllowed(moved, papa.sipAddress, CallDirection.CONTACT_TO_CHILD, false))
        assertFalse(ContactCheck.stillAllowed(moved, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, true))
    }

    @Test
    fun contactCheck_rightRemovedForThisDirection_isRefused() {
        val noIncoming = papa.copy(canCallChild = false)
        assertFalse(ContactCheck.stillAllowed(noIncoming, papa.sipAddress, CallDirection.CONTACT_TO_CHILD, false))
        assertTrue(ContactCheck.stillAllowed(noIncoming, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, false))
        val noOutgoing = papa.copy(childCanCall = false)
        assertFalse(ContactCheck.stillAllowed(noOutgoing, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, false))
        assertTrue(ContactCheck.stillAllowed(noOutgoing, papa.sipAddress, CallDirection.CONTACT_TO_CHILD, false))
    }

    @Test
    fun contactCheck_verificationCall_ignoresRights() {
        val noRights = papa.copy(canCallChild = false, childCanCall = false)
        assertTrue(ContactCheck.stillAllowed(noRights, papa.sipAddress, CallDirection.CHILD_TO_CONTACT, true))
    }

    @Test
    fun normalCall_opensOnlyForZrtpVerifiedWithoutMismatch_exhaustive() {
        for (zrtp in listOf(true, false)) for (sas in listOf(true, false)) for (mismatch in listOf(true, false)) {
            for (elapsed in listOf(0L, timeout - 1, timeout, timeout * 100)) {
                val decision = decide(input(zrtp, sas, mismatch, elapsed, timeout, isVerificationCall = false))
                val shouldOpen = zrtp && sas && !mismatch
                assertEquals("zrtp=$zrtp sas=$sas mismatch=$mismatch elapsed=$elapsed", shouldOpen, decision == GateDecision.OPEN)
            }
        }
    }
}
