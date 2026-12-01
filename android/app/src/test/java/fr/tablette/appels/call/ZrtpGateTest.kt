package fr.tablette.appels.call

import org.junit.Assert.assertEquals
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
    ) = GateInput(isZrtp, sasVerified, cacheMismatch, elapsedMs, timeoutMs, isVerificationCall)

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
