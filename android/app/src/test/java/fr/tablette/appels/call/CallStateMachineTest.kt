package fr.tablette.appels.call

import fr.tablette.appels.call.CallAction.AllowCapture
import fr.tablette.appels.call.CallAction.BlockCapture
import fr.tablette.appels.call.CallAction.BringAppToFront
import fr.tablette.appels.call.CallAction.LaunchSignalVideoCall
import fr.tablette.appels.call.CallAction.SendAnswer
import fr.tablette.appels.call.CallAction.SendDecline
import fr.tablette.appels.call.CallAction.SendHangUp
import fr.tablette.appels.call.CallAction.Speak
import fr.tablette.appels.call.CallEvent.CallEndingSoon
import fr.tablette.appels.call.CallEvent.ChildAnswered
import fr.tablette.appels.call.CallEvent.ChildConfirmedOutgoing
import fr.tablette.appels.call.CallEvent.ChildDeclined
import fr.tablette.appels.call.CallEvent.Denied
import fr.tablette.appels.call.CallEvent.HangUpRequested
import fr.tablette.appels.call.CallEvent.OutgoingImpossible
import fr.tablette.appels.call.CallEvent.SignalCallActive
import fr.tablette.appels.call.CallEvent.SignalCallNotificationsGone
import fr.tablette.appels.call.CallEvent.SignalIncomingRinging
import fr.tablette.appels.call.CallEvent.SignalUnavailable
import fr.tablette.appels.call.CallEvent.Timeout
import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.Settings
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStateMachineTest {

    private val zone = ZoneId.of("Europe/Paris")
    private val settings = Settings() // 8:00-19:30 tous les jours, 20 min max, sonnerie 45 s

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
    private val maman = Contact(id = "maman", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432")

    private val t0 = at(2026, 12, 2, 10, 0)

    private val idle = CallState.Idle(4)
    private val ended = CallState.Ended(4, papa, CallOutcome.COMPLETED)
    private val outgoing = CallState.Outgoing(5, papa, t0)
    private val incoming = CallState.Incoming(5, papa, "ring", t0)
    private val connecting = CallState.Connecting(5, papa, "ring", t0, t0 + 5_000)
    private val inCall = CallState.InCall(5, papa, CallDirection.CONTACT_TO_CHILD, "call", t0, t0 + 8_000)

    private val allStates: List<CallState> = listOf(idle, ended, outgoing, incoming, connecting, inCall)

    /** Every kind of event, with matching and stale call ids, same and other notification keys. */
    private val allEvents: List<CallEvent> = buildList {
        add(ChildConfirmedOutgoing(papa))
        add(ChildConfirmedOutgoing(papa.copy(childCanCall = false)))
        add(SignalIncomingRinging(null, "other"))
        add(SignalIncomingRinging(maman, "other"))
        add(SignalIncomingRinging(papa, "ring"))
        add(SignalIncomingRinging(papa.copy(canCallChild = false), "other"))
        // Meme cle que l'appel en cours (Signal reutilise un identifiant pour chaque sonnerie).
        add(SignalIncomingRinging(null, "ring"))
        add(SignalIncomingRinging(maman, "ring"))
        add(SignalIncomingRinging(null, "call"))
        add(SignalIncomingRinging(maman, "call"))
        add(OutgoingImpossible(papa, "test"))
        add(ChildAnswered)
        add(ChildDeclined)
        add(HangUpRequested)
        add(SignalCallActive("call"))
        add(SignalCallActive("call2"))
        add(SignalCallNotificationsGone)
        add(SignalUnavailable("test"))
        add(CallEndingSoon(5))
        add(CallEndingSoon(3))
        for (kind in TimeoutKind.entries) for (id in listOf(3L, 4L, 5L)) add(Timeout(kind, id))
        for (reason in DenyReason.entries) {
            add(Denied(papa, reason, CallDirection.CHILD_TO_CONTACT))
            add(Denied(maman, reason, CallDirection.CONTACT_TO_CHILD, "other"))
            add(Denied(papa, reason, CallDirection.CONTACT_TO_CHILD, "ring"))
            add(Denied(maman, reason, CallDirection.CONTACT_TO_CHILD, "ring"))
            add(Denied(maman, reason, CallDirection.CONTACT_TO_CHILD, "call"))
            add(Denied(null, reason, CallDirection.CONTACT_TO_CHILD, null))
        }
    }

    private fun reduce(s: CallState, e: CallEvent, now: Long = t0 + 60_000) =
        CallStateMachine.reduce(s, e, now, settings, zone)

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun logs(t: Transition) = t.actions.filterIsInstance<CallAction.Log>().map { it.entry }

    // --- Invariants, verifies sur toutes les paires (etat, evenement) ----------

    @Test
    fun allowCaptureOnlyRightAfterTheChildsTap() {
        for (s in allStates) for (e in allEvents) {
            val t = reduce(s, e)
            if (AllowCapture !in t.actions) continue
            val permitted = (e is ChildConfirmedOutgoing && s.isFree && e.contact.childCanCall) ||
                (e == ChildAnswered && s is CallState.Incoming)
            assertTrue("AllowCapture on $e from $s", permitted)
            assertEquals("AllowCapture must come first ($e from $s)", AllowCapture, t.actions.first())
        }
    }

    @Test
    fun allowCaptureComesBeforeSignalIsAskedToStartOrAnswer() {
        assertEquals(listOf(AllowCapture, LaunchSignalVideoCall(papa)), reduce(idle, ChildConfirmedOutgoing(papa)).actions)
        assertEquals(listOf(AllowCapture, SendAnswer("ring")), reduce(incoming, ChildAnswered).actions)
    }

    @Test
    fun everyTransitionToEndedOrIdleBlocksCapture() {
        for (s in allStates) for (e in allEvents) {
            val t = reduce(s, e)
            val ends = (t.state is CallState.Ended || t.state is CallState.Idle) && t.state != s
            if (ends) assertTrue("BlockCapture missing on $e from $s", BlockCapture in t.actions)
        }
    }

    @Test
    fun endOfCallBlocksCaptureBeforeAnythingElse() {
        for (s in listOf(outgoing, incoming, connecting, inCall)) for (e in allEvents) {
            val t = reduce(s, e)
            if (t.state is CallState.Ended) assertEquals("$e from $s", BlockCapture, t.actions.first())
        }
    }

    @Test
    fun everyTimeoutBlocksCaptureUnlessItIsStale() {
        for (s in allStates) for (e in allEvents.filterIsInstance<Timeout>()) {
            val t = reduce(s, e)
            if (s.isFree || t.state != s) {
                assertTrue("BlockCapture missing on $e from $s", BlockCapture in t.actions)
            } else {
                // Minuteur d'un autre appel ou d'une phase passee : l'appel en cours n'est pas touche.
                assertEquals("$e from $s", s, t.state)
                assertTrue("$e from $s", t.actions.isEmpty())
            }
        }
    }

    @Test
    fun timeoutOfTheCurrentPhaseEndsTheCall() {
        assertEquals(CallOutcome.SIGNAL_UNAVAILABLE, (reduce(outgoing, Timeout(TimeoutKind.OUTGOING_START, 5)).state as CallState.Ended).outcome)
        assertEquals(CallOutcome.NO_ANSWER, (reduce(incoming, Timeout(TimeoutKind.RING, 5)).state as CallState.Ended).outcome)
        assertEquals(CallOutcome.SIGNAL_UNAVAILABLE, (reduce(connecting, Timeout(TimeoutKind.CONNECT, 5)).state as CallState.Ended).outcome)
        assertEquals(CallOutcome.TIME_LIMIT, (reduce(inCall, Timeout(TimeoutKind.MAX_DURATION, 5)).state as CallState.Ended).outcome)
        assertEquals(CallState.Idle(4), reduce(ended, Timeout(TimeoutKind.ENDED_DISPLAY, 4)).state)
    }

    @Test
    fun staleTimerFromAnOlderCallIsIgnored() {
        val t = reduce(incoming, Timeout(TimeoutKind.RING, 4))
        assertEquals(incoming, t.state)
        assertTrue(t.actions.isEmpty())
    }

    @Test
    fun unknownCallerIsDeclinedWithoutRinging() {
        for (s in listOf(idle, ended)) {
            val t = reduce(s, SignalIncomingRinging(null, "k1"))
            assertEquals(s, t.state)
            assertTrue(SendDecline("k1") in t.actions)
            assertFalse(BringAppToFront in t.actions)
            assertFalse(AllowCapture in t.actions)
            assertEquals(listOf(null), logs(t).map { it.contactId })
            assertEquals(CallOutcome.DENIED_BY_RULES, logs(t).single().outcome)
        }
    }

    @Test
    fun deniedIncomingCallIsDeclinedSilently() {
        val t = reduce(idle, Denied(papa, DenyReason.OUTSIDE_CALL_HOURS, CallDirection.CONTACT_TO_CHILD, "k1"))
        assertEquals(idle, t.state)
        assertTrue(SendDecline("k1") in t.actions)
        assertTrue(t.actions.none { it is Speak || it == BringAppToFront })
        assertEquals("papa", logs(t).single().contactId)
    }

    @Test
    fun busyDeclinesTheSecondCallWithoutTouchingTheFirst() {
        for (s in listOf(outgoing, incoming, connecting, inCall)) {
            for (e in listOf(SignalIncomingRinging(maman, "k2"), SignalIncomingRinging(null, "k2"))) {
                val t = reduce(s, e)
                assertEquals("$e from $s", s, t.state)
                assertTrue(SendDecline("k2") in t.actions)
                assertFalse(BlockCapture in t.actions)
                assertFalse(BringAppToFront in t.actions)
            }
            assertEquals(CallOutcome.BUSY, logs(reduce(s, SignalIncomingRinging(maman, "k2"))).single().outcome)
            val denied = reduce(s, Denied(maman, DenyReason.BUSY, CallDirection.CONTACT_TO_CHILD, "k2"))
            assertEquals(s, denied.state)
            assertTrue(SendDecline("k2") in denied.actions)
        }
    }

    // --- Deroules ------------------------------------------------------------

    @Test
    fun outgoingHappyPath() {
        val start = reduce(idle, ChildConfirmedOutgoing(papa), now = t0)
        val out = start.state as CallState.Outgoing
        assertEquals(5L, out.callId)
        assertEquals(CallUiState.Outgoing(papa), CallStateMachine.toUiState(out))

        val active = reduce(out, SignalCallActive("call"), now = t0 + 3_000)
        val call = active.state as CallState.InCall
        assertEquals(CallDirection.CHILD_TO_CONTACT, call.direction)
        assertTrue(active.actions.isEmpty())

        val gone = reduce(call, SignalCallNotificationsGone, now = t0 + 63_000)
        assertEquals(CallState.Ended(5, papa, CallOutcome.COMPLETED), gone.state)
        assertTrue(BringAppToFront in gone.actions)
        val entry = logs(gone).single()
        assertEquals(60L, entry.durationSeconds)
        assertEquals(CallDirection.CHILD_TO_CONTACT, entry.direction)
        assertEquals(t0, entry.atEpochMs)
    }

    @Test
    fun outgoingLaunchFailureEndsAsSignalUnavailable() {
        val t = reduce(outgoing, SignalUnavailable("ROW_MISSING"))
        assertEquals(CallState.Ended(5, papa, CallOutcome.SIGNAL_UNAVAILABLE), t.state)
        assertEquals(BlockCapture, t.actions.first())
    }

    @Test
    fun goneBeforeAnySignalNotificationIsIgnoredWhileOutgoing() {
        assertEquals(outgoing, reduce(outgoing, SignalCallNotificationsGone).state)
    }

    @Test
    fun deniedOutgoingSpeaksTheReasonInFrench() {
        val night = at(2026, 12, 2, 21, 0) // apres 19:30
        val t = CallStateMachine.reduce(idle, Denied(papa, DenyReason.OUTSIDE_CALL_HOURS, CallDirection.CHILD_TO_CONTACT), night, settings, zone)
        assertEquals(CallState.Ended(5, papa, CallOutcome.DENIED_BY_RULES), t.state)
        assertTrue(Speak("Papa dort, on l'appellera demain") in t.actions)
        assertTrue(BlockCapture in t.actions)
        assertFalse(AllowCapture in t.actions)
        assertTrue(t.actions.none { it is LaunchSignalVideoCall })
    }

    @Test
    fun denyTextSaysLaterWhenAnotherWindowStartsToday() {
        val split = settings.copy(callWindows = (1..7).associateWith { listOf(DailyWindow(8 * 60, 12 * 60), DailyWindow(15 * 60, 19 * 60)) })
        val nap = at(2026, 12, 2, 13, 0)
        assertEquals("Papa dort, on l'appellera plus tard", CallStateMachine.denyText(papa, DenyReason.OUTSIDE_CALL_HOURS, split, nap, zone))
        assertEquals("Papa se repose, on l'appellera plus tard", CallStateMachine.denyText(papa, DenyReason.PAUSED, split, nap, zone))
        assertEquals("On a déjà appelé Papa, on réessaiera plus tard", CallStateMachine.denyText(papa, DenyReason.TOO_MANY_ATTEMPTS, split, nap, zone))
    }

    @Test
    fun contactWithoutTheRightToBeCalledIsNotCalled() {
        val t = reduce(idle, ChildConfirmedOutgoing(papa.copy(childCanCall = false)))
        assertTrue(t.state is CallState.Ended)
        assertFalse(AllowCapture in t.actions)
        assertTrue(t.actions.none { it is LaunchSignalVideoCall })
    }

    @Test
    fun incomingRingsOurScreenAndNothingIsAnswered() {
        val t = reduce(idle, SignalIncomingRinging(papa, "ring"), now = t0)
        assertEquals(CallState.Incoming(5, papa, "ring", t0), t.state)
        assertTrue(BringAppToFront in t.actions)
        assertTrue(t.actions.none { it == AllowCapture || it is SendAnswer })
        assertEquals(CallUiState.Incoming(papa), CallStateMachine.toUiState(t.state))
    }

    @Test
    fun callerWithoutTheRightToCallIsDeclined() {
        val t = reduce(idle, SignalIncomingRinging(papa.copy(canCallChild = false), "ring"))
        assertEquals(idle, t.state)
        assertTrue(SendDecline("ring") in t.actions)
    }

    @Test
    fun incomingAnsweredThenConnected() {
        val answered = reduce(incoming, ChildAnswered, now = t0 + 5_000)
        val c = answered.state as CallState.Connecting
        assertEquals(CallUiState.InCall(papa, t0 + 5_000), CallStateMachine.toUiState(c))

        // Signal remplace la notification de sonnerie par celle de l'appel (autre cle).
        val active = reduce(c, SignalCallActive("call"), now = t0 + 7_000)
        assertEquals(CallState.InCall(5, papa, CallDirection.CONTACT_TO_CHILD, "call", t0, t0 + 7_000), active.state)
        assertTrue(active.actions.isEmpty())
    }

    @Test
    fun answeredOutsideOurGreenButtonIsHungUp() {
        val t = reduce(incoming, SignalCallActive("call"))
        assertEquals(CallOutcome.CANCELLED, (t.state as CallState.Ended).outcome)
        assertEquals(BlockCapture, t.actions.first())
        assertTrue(SendHangUp("call") in t.actions)
        assertFalse(AllowCapture in t.actions)
    }

    @Test
    fun unexpectedSignalCallWhileIdleIsHungUp() {
        val t = reduce(idle, SignalCallActive("call"))
        assertEquals(idle, t.state)
        assertTrue(SendHangUp("call") in t.actions)
        assertTrue(BlockCapture in t.actions)
    }

    @Test
    fun childDeclinesTheIncomingCall() {
        val t = reduce(incoming, ChildDeclined)
        assertEquals(CallState.Ended(5, papa, CallOutcome.DECLINED), t.state)
        assertEquals(listOf(BlockCapture, SendDecline("ring"), BringAppToFront), t.actions.filterNot { it is CallAction.Log })
    }

    @Test
    fun callerHangsUpWhileRinging() {
        assertEquals(CallOutcome.CANCELLED, (reduce(incoming, SignalCallNotificationsGone).state as CallState.Ended).outcome)
    }

    @Test
    fun rulesRefusalAtAnswerTimeDeclinesTheRingingCall() {
        val t = reduce(incoming, Denied(papa, DenyReason.PAUSED, CallDirection.CONTACT_TO_CHILD, "ring"))
        assertEquals(CallOutcome.DENIED_BY_RULES, (t.state as CallState.Ended).outcome)
        assertTrue(SendDecline("ring") in t.actions)
        assertFalse(AllowCapture in t.actions)
    }

    @Test
    fun ringingNotificationUpdateIsNotASecondCall() {
        val t = reduce(incoming, SignalIncomingRinging(papa, "ring"))
        assertEquals(incoming, t.state)
        assertTrue(t.actions.isEmpty())
    }

    // --- Meme notification, autre appelant -------------------------------------

    @Test
    fun sameKeyRingFromAnotherCallerEndsTheIncomingCallAndIsNeverAnswered() {
        for (e in listOf(SignalIncomingRinging(null, "ring"), SignalIncomingRinging(maman, "ring"))) {
            val t = reduce(incoming, e)
            val ended = t.state as CallState.Ended
            assertEquals("$e", CallOutcome.CANCELLED, ended.outcome)
            assertEquals(BlockCapture, t.actions.first())
            assertTrue(SendDecline("ring") in t.actions)
            assertTrue(t.actions.none { it == AllowCapture || it is SendAnswer })
            // Le bouton vert, appuye juste apres, ne decroche rien.
            val tap = reduce(ended, ChildAnswered)
            assertTrue(tap.actions.none { it == AllowCapture || it is SendAnswer })
        }
    }

    @Test
    fun sameKeyRingFromAnotherCallerWhileConnectingHangsUp() {
        for (e in listOf(SignalIncomingRinging(null, "ring"), SignalIncomingRinging(maman, "ring"))) {
            val t = reduce(connecting, e)
            assertEquals("$e", CallOutcome.CANCELLED, (t.state as CallState.Ended).outcome)
            assertEquals(BlockCapture, t.actions.first())
            assertTrue(SendHangUp("ring") in t.actions)
        }
        // Notre appelant, meme cle : simple mise a jour.
        assertEquals(connecting, reduce(connecting, SignalIncomingRinging(papa, "ring")).state)
    }

    @Test
    fun sameKeyDeniedRingWhileConnecting() {
        val other = reduce(connecting, Denied(maman, DenyReason.BUSY, CallDirection.CONTACT_TO_CHILD, "ring"))
        assertEquals(CallOutcome.CANCELLED, (other.state as CallState.Ended).outcome)
        assertEquals(BlockCapture, other.actions.first())
        val same = reduce(connecting, Denied(papa, DenyReason.BUSY, CallDirection.CONTACT_TO_CHILD, "ring"))
        assertEquals(connecting, same.state)
        assertTrue(same.actions.isEmpty())
    }

    @Test
    fun ringReplacingTheCallNotificationEndsTheCall() {
        for (e in listOf(SignalIncomingRinging(null, "call"), SignalIncomingRinging(maman, "call"))) {
            val t = reduce(inCall, e)
            assertEquals("$e", CallOutcome.COMPLETED, (t.state as CallState.Ended).outcome)
            assertEquals(BlockCapture, t.actions.first())
            assertTrue(SendDecline("call") in t.actions)
        }
        val denied = reduce(inCall, Denied(maman, DenyReason.BUSY, CallDirection.CONTACT_TO_CHILD, "call"))
        assertTrue(denied.state is CallState.Ended)
        assertEquals(BlockCapture, denied.actions.first())
    }

    // --- Sonnerie sortante longue (Signal sans Telecom) -----------------------

    @Test
    fun outgoingRingingSeenLateStillBecomesTheCall() {
        // La notification de sonnerie sortante arrive avant le delai de 15 s : l'appel continue ensuite.
        val active = reduce(outgoing, SignalCallActive("out"), now = t0 + 2_000)
        val call = active.state as CallState.InCall
        assertTrue(active.actions.isEmpty())
        // Le minuteur de demarrage de l'appel sortant est maintenant perime : il ne coupe rien.
        val stale = reduce(call, Timeout(TimeoutKind.OUTGOING_START, 5), now = t0 + 15_000)
        assertEquals(call, stale.state)
        assertTrue(stale.actions.isEmpty())
        // Le parent decroche a 30 s : meme notification, rien ne change.
        assertEquals(call, reduce(call, SignalCallActive("out"), now = t0 + 30_000).state)
        // Bouton rouge pendant la sonnerie : Signal annule l'appel.
        val red = reduce(call, HangUpRequested)
        assertTrue(SendHangUp("out") in red.actions)
    }

    // --- Appel impossible a surveiller ------------------------------------------

    @Test
    fun outgoingImpossibleEndsWithoutCapture() {
        val t = reduce(idle, OutgoingImpossible(papa, "overlay"))
        assertEquals(CallState.Ended(5, papa, CallOutcome.SIGNAL_UNAVAILABLE), t.state)
        assertTrue(BlockCapture in t.actions)
        assertTrue(t.actions.none { it == AllowCapture || it is LaunchSignalVideoCall })
        assertEquals(CallOutcome.SIGNAL_UNAVAILABLE, logs(t).single().outcome)
        for (s in listOf(outgoing, incoming, connecting, inCall)) {
            val busy = reduce(s, OutgoingImpossible(papa, "overlay"))
            assertEquals(s, busy.state)
            assertTrue(busy.actions.isEmpty())
        }
    }

    @Test
    fun maxDurationWarnsThenHangsUp() {
        val warn = reduce(inCall, CallEndingSoon(5))
        assertEquals(inCall, warn.state)
        assertEquals(listOf(Speak("On va bientôt dire au revoir")), warn.actions)

        val end = reduce(inCall, Timeout(TimeoutKind.MAX_DURATION, 5))
        assertEquals(CallOutcome.TIME_LIMIT, (end.state as CallState.Ended).outcome)
        assertEquals(BlockCapture, end.actions.first())
        assertTrue(SendHangUp("call") in end.actions)
    }

    @Test
    fun hangUpDuringCall() {
        val t = reduce(inCall, HangUpRequested)
        assertEquals(CallOutcome.COMPLETED, (t.state as CallState.Ended).outcome)
        assertTrue(SendHangUp("call") in t.actions)
    }

    @Test
    fun signalSwappingItsCallNotificationKeepsTheCall() {
        val t = reduce(inCall, SignalCallActive("call2"))
        assertEquals(inCall.copy(key = "call2"), t.state)
        assertTrue(t.actions.isEmpty())
    }

    @Test
    fun newCallIsAcceptedDuringTheEndedScreen() {
        val t = reduce(ended, SignalIncomingRinging(maman, "k3"))
        assertEquals(5L, (t.state as CallState.Incoming).callId)
    }

    @Test
    fun timersMatchTheSettings() {
        assertEquals(
            listOf(TimerSpec(Timeout(TimeoutKind.RING, 5), 45_000)),
            CallStateMachine.timersFor(incoming, settings),
        )
        assertEquals(
            listOf(TimerSpec(Timeout(TimeoutKind.OUTGOING_START, 5), 15_000)),
            CallStateMachine.timersFor(outgoing, settings),
        )
        assertEquals(
            listOf(
                TimerSpec(Timeout(TimeoutKind.MAX_DURATION, 5), 20 * 60_000L),
                TimerSpec(CallEndingSoon(5), 19 * 60_000L),
            ),
            CallStateMachine.timersFor(inCall, settings),
        )
        // Une minute maximum : pas d'avertissement.
        assertEquals(1, CallStateMachine.timersFor(inCall, settings.copy(maxCallMinutes = 1)).size)
        assertTrue(CallStateMachine.timersFor(idle, settings).isEmpty())
        assertEquals(TimeoutKind.ENDED_DISPLAY, (CallStateMachine.timersFor(ended, settings).single().event as Timeout).kind)
    }

    @Test
    fun uiStateMapping() {
        assertEquals(CallUiState.Idle, CallStateMachine.toUiState(idle))
        assertEquals(CallUiState.Ended(papa, CallOutcome.COMPLETED), CallStateMachine.toUiState(ended))
        assertEquals(CallUiState.InCall(papa, t0 + 8_000), CallStateMachine.toUiState(inCall))
    }

    @Test
    fun callLogNeverHoldsAPhoneNumber() {
        for (s in allStates) for (e in allEvents) {
            for (entry in logs(reduce(s, e))) {
                assertFalse(entry.toString().contains("612345678"))
                assertFalse(entry.toString().contains("698765432"))
            }
        }
    }
}
