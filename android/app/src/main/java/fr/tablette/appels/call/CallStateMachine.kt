package fr.tablette.appels.call

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.Settings
import java.time.Instant
import java.time.ZoneId

/*
 * Pure call state machine (no Android, no clock): reduce(state, event, nowMs, settings) gives the
 * next state and the actions SignalCallEngine must execute, in order.
 *
 * Invariants (enforced by guard() below and by CallStateMachineTest):
 * - AllowCapture only right after ChildConfirmedOutgoing (from a free state) or ChildAnswered (from
 *   Incoming), and always as the FIRST action, before Signal is asked to start or answer.
 * - BlockCapture on every transition to Ended or Idle, and on every timeout that ends the call or
 *   arrives while no call is active. A timer left over from an older call (other callId) or from an
 *   earlier phase of this call is ignored: it never touches the capture of the current call.
 * - Unknown caller: SendDecline at once, no ringing (the state does not change).
 * - Busy: any second incoming call is declined, the current call is not touched.
 * - Signal reuses one notification id for every ring: a ring on the CURRENT call's key from
 *   another caller (or an unknown one, or a group) means our caller is gone. The current call ends
 *   (capture blocked) and the new ring is declined. The green button can never answer it.
 */

/** Internal state, richer than CallUiState. callId grows at each new call. */
sealed interface CallState {
    val callId: Long

    data class Idle(override val callId: Long = 0L) : CallState

    /** The child confirmed: Signal is asked to start a video call, no Signal notification seen yet. */
    data class Outgoing(override val callId: Long, val contact: Contact, val startedAtMs: Long) : CallState

    /** Signal rings for an approved contact: our screen rings, nothing is answered. */
    data class Incoming(override val callId: Long, val contact: Contact, val key: String, val startedAtMs: Long) : CallState

    /** The child tapped green: capture allowed, Signal asked to answer, waiting for its call notification. */
    data class Connecting(
        override val callId: Long,
        val contact: Contact,
        val key: String,
        val startedAtMs: Long,
        val answeredAtMs: Long,
    ) : CallState

    /** Signal shows an ongoing call (its own screen is in front). */
    data class InCall(
        override val callId: Long,
        val contact: Contact,
        val direction: CallDirection,
        val key: String,
        val startedAtMs: Long,
        val connectedAtMs: Long,
    ) : CallState

    data class Ended(override val callId: Long, val contact: Contact?, val outcome: CallOutcome) : CallState
}

/** No call: a new call may start. */
val CallState.isFree: Boolean get() = this is CallState.Idle || this is CallState.Ended

val CallState.isBusy: Boolean get() = !isFree

/** States where Signal's own call screen is expected in front of ours. */
val CallState.signalMayBeInFront: Boolean
    get() = this is CallState.Outgoing || this is CallState.Connecting || this is CallState.InCall

enum class TimeoutKind { RING, OUTGOING_START, CONNECT, MAX_DURATION, ENDED_DISPLAY }

sealed interface CallEvent {
    /** The child tapped the green button of the confirmation screen (rules already checked). */
    data class ChildConfirmedOutgoing(val contact: Contact) : CallEvent

    /**
     * The child tapped green but the call cannot be watched safely (no notification listener, no
     * way back to our screen): ends at once as SIGNAL_UNAVAILABLE, capture never opened.
     */
    data class OutgoingImpossible(val contact: Contact, val reason: String) : CallEvent

    /** Signal rings. [contact] is null for an unknown caller or a group call. Rules already allowed it. */
    data class SignalIncomingRinging(val contact: Contact?, val key: String) : CallEvent

    data object ChildAnswered : CallEvent
    data object ChildDeclined : CallEvent

    /** Red button, call watchdog, contact removed, engine stopped. */
    data object HangUpRequested : CallEvent

    /** A Signal ongoing-call notification (outgoing ringing or established) appeared. */
    data class SignalCallActive(val key: String) : CallEvent

    /** Every Signal call notification disappeared (after a short grace period). */
    data object SignalCallNotificationsGone : CallEvent

    /** Signal could not be started or asked to answer (missing, no permission, no contact row...). */
    data class SignalUnavailable(val reason: String) : CallEvent

    data class Timeout(val kind: TimeoutKind, val callId: Long) : CallEvent

    /** One minute before the maximum duration. */
    data class CallEndingSoon(val callId: Long) : CallEvent

    /** The rules refused a call. [key] is the Signal notification of a refused incoming call. */
    data class Denied(
        val contact: Contact?,
        val reason: DenyReason,
        val direction: CallDirection,
        val key: String? = null,
    ) : CallEvent
}

sealed interface CallAction {
    data object AllowCapture : CallAction
    data object BlockCapture : CallAction
    data class LaunchSignalVideoCall(val contact: Contact) : CallAction
    data class SendAnswer(val key: String) : CallAction
    data class SendDecline(val key: String) : CallAction

    /** Hang up the Signal call of this notification, or any Signal call when null or gone. */
    data class SendHangUp(val key: String?) : CallAction
    data object BringAppToFront : CallAction
    data class Speak(val text: String) : CallAction
    data class Log(val entry: CallLogEntry) : CallAction
}

data class Transition(val state: CallState, val actions: List<CallAction> = emptyList())

/** A timer the engine must start when it enters a state: [event] is dispatched after [delayMs]. */
data class TimerSpec(val event: CallEvent, val delayMs: Long)

object CallStateMachine {

    const val CALL_ENDING_SOON_TEXT = "On va bientôt dire au revoir"
    const val OUTGOING_START_TIMEOUT_MS = 15_000L
    const val CONNECT_TIMEOUT_MS = 20_000L
    const val ENDED_DISPLAY_MS = 3_000L
    private const val MIN_RING_SECONDS = 5
    private const val MAX_CALL_MINUTES_CAP = 24 * 60

    fun reduce(
        state: CallState,
        event: CallEvent,
        nowMs: Long,
        settings: Settings,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Transition {
        val t = when (state) {
            is CallState.Idle, is CallState.Ended -> fromFree(state, event, nowMs, settings, zone)
            is CallState.Outgoing -> fromOutgoing(state, event, nowMs)
            is CallState.Incoming -> fromIncoming(state, event, nowMs)
            is CallState.Connecting -> fromConnecting(state, event, nowMs)
            is CallState.InCall -> fromInCall(state, event, nowMs)
        }
        return guard(state, event, t)
    }

    /** Timers to start when the engine enters [state] (a new phase: other class or other callId). */
    fun timersFor(state: CallState, settings: Settings): List<TimerSpec> = when (state) {
        is CallState.Idle -> emptyList()
        is CallState.Outgoing ->
            listOf(TimerSpec(CallEvent.Timeout(TimeoutKind.OUTGOING_START, state.callId), OUTGOING_START_TIMEOUT_MS))
        is CallState.Incoming -> {
            val ringMs = settings.ringTimeoutSeconds.coerceAtLeast(MIN_RING_SECONDS) * 1000L
            listOf(TimerSpec(CallEvent.Timeout(TimeoutKind.RING, state.callId), ringMs))
        }
        is CallState.Connecting ->
            listOf(TimerSpec(CallEvent.Timeout(TimeoutKind.CONNECT, state.callId), CONNECT_TIMEOUT_MS))
        is CallState.InCall -> {
            val minutes = settings.maxCallMinutes.coerceIn(1, MAX_CALL_MINUTES_CAP)
            val maxMs = minutes * 60_000L
            buildList {
                add(TimerSpec(CallEvent.Timeout(TimeoutKind.MAX_DURATION, state.callId), maxMs))
                if (minutes >= 2) add(TimerSpec(CallEvent.CallEndingSoon(state.callId), maxMs - 60_000L))
            }
        }
        is CallState.Ended ->
            listOf(TimerSpec(CallEvent.Timeout(TimeoutKind.ENDED_DISPLAY, state.callId), ENDED_DISPLAY_MS))
    }

    fun toUiState(state: CallState): CallUiState = when (state) {
        is CallState.Idle -> CallUiState.Idle
        is CallState.Outgoing -> CallUiState.Outgoing(state.contact)
        is CallState.Incoming -> CallUiState.Incoming(state.contact)
        // Capture ouverte et ecran de Signal devant : c'est deja l'appel pour l'enfant.
        is CallState.Connecting -> CallUiState.InCall(state.contact, state.answeredAtMs)
        is CallState.InCall -> CallUiState.InCall(state.contact, state.connectedAtMs)
        is CallState.Ended -> CallUiState.Ended(state.contact, state.outcome)
    }

    /** Sentence spoken when the rules refuse the child's call. French, no text-only information. */
    fun denyText(
        contact: Contact?,
        reason: DenyReason,
        settings: Settings,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val name = contact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: return "On ne peut pas appeler maintenant, on réessaiera plus tard"
        return when (reason) {
            DenyReason.OUTSIDE_CALL_HOURS ->
                if (hasWindowLaterToday(settings, nowMs, zone)) "$name dort, on l'appellera plus tard"
                else "$name dort, on l'appellera demain"
            DenyReason.PAUSED -> "$name se repose, on l'appellera plus tard"
            DenyReason.TOO_MANY_ATTEMPTS -> "On a déjà appelé $name, on réessaiera plus tard"
            DenyReason.BUSY -> "$name est déjà au téléphone, on réessaiera plus tard"
            DenyReason.NOT_WHITELISTED, DenyReason.NOT_PERMITTED ->
                "On ne peut pas appeler $name maintenant, on réessaiera plus tard"
        }
    }

    // -----------------------------------------------------------------------
    // Transitions
    // -----------------------------------------------------------------------

    private fun fromFree(state: CallState, event: CallEvent, nowMs: Long, settings: Settings, zone: ZoneId): Transition {
        val nextId = state.callId + 1
        return when (event) {
            is CallEvent.ChildConfirmedOutgoing ->
                if (!event.contact.childCanCall) {
                    deniedOutgoing(nextId, event.contact, DenyReason.NOT_PERMITTED, nowMs, settings, zone)
                } else {
                    Transition(
                        CallState.Outgoing(nextId, event.contact, nowMs),
                        listOf(CallAction.AllowCapture, CallAction.LaunchSignalVideoCall(event.contact)),
                    )
                }
            is CallEvent.OutgoingImpossible ->
                Transition(
                    CallState.Ended(nextId, event.contact, CallOutcome.SIGNAL_UNAVAILABLE),
                    listOf(
                        CallAction.BlockCapture,
                        log(nowMs, event.contact, CallDirection.CHILD_TO_CONTACT, CallOutcome.SIGNAL_UNAVAILABLE),
                    ),
                )
            is CallEvent.SignalIncomingRinging -> {
                val contact = event.contact
                if (contact == null || !contact.canCallChild) {
                    refuseWhileFree(state, event.key, contact, CallOutcome.DENIED_BY_RULES, nowMs)
                } else {
                    // Appel autorise : notre ecran sonne. Rien n'est decroche ici.
                    Transition(
                        CallState.Incoming(nextId, contact, event.key, nowMs),
                        listOf(CallAction.BlockCapture, CallAction.BringAppToFront),
                    )
                }
            }
            is CallEvent.Denied -> when (event.direction) {
                CallDirection.CHILD_TO_CONTACT -> deniedOutgoing(nextId, event.contact, event.reason, nowMs, settings, zone)
                CallDirection.CONTACT_TO_CHILD -> {
                    val key = event.key
                    if (key == null) Transition(state, listOf(CallAction.BlockCapture))
                    else refuseWhileFree(state, key, event.contact, outcomeFor(event.reason), nowMs)
                }
            }
            is CallEvent.SignalCallActive ->
                // Appel Signal que nous n'avons ni lance ni accepte : coupe.
                Transition(
                    state,
                    listOf(
                        CallAction.BlockCapture,
                        CallAction.SendHangUp(event.key),
                        CallAction.BringAppToFront,
                        log(nowMs, null, CallDirection.CONTACT_TO_CHILD, CallOutcome.DENIED_BY_RULES),
                    ),
                )
            is CallEvent.Timeout ->
                if (state is CallState.Ended && event.kind == TimeoutKind.ENDED_DISPLAY && event.callId == state.callId) {
                    Transition(CallState.Idle(state.callId), listOf(CallAction.BlockCapture))
                } else {
                    Transition(state, listOf(CallAction.BlockCapture))
                }
            CallEvent.ChildDeclined, CallEvent.HangUpRequested -> Transition(state, listOf(CallAction.BlockCapture))
            CallEvent.ChildAnswered, CallEvent.SignalCallNotificationsGone,
            is CallEvent.SignalUnavailable, is CallEvent.CallEndingSoon -> Transition(state)
        }
    }

    private fun fromOutgoing(s: CallState.Outgoing, event: CallEvent, nowMs: Long): Transition = when (event) {
        is CallEvent.SignalCallActive ->
            Transition(CallState.InCall(s.callId, s.contact, CallDirection.CHILD_TO_CONTACT, event.key, s.startedAtMs, nowMs))
        is CallEvent.SignalIncomingRinging -> refuseWhileBusy(s, event.key, event.contact, busyOutcome(event.contact), nowMs)
        is CallEvent.Denied -> deniedWhileBusy(s, event, nowMs, currentKey = null)
        CallEvent.ChildDeclined, CallEvent.HangUpRequested ->
            end(s, CallOutcome.CANCELLED, nowMs, listOf(CallAction.SendHangUp(null)))
        is CallEvent.SignalUnavailable -> end(s, CallOutcome.SIGNAL_UNAVAILABLE, nowMs)
        is CallEvent.Timeout ->
            if (event.callId == s.callId && event.kind == TimeoutKind.OUTGOING_START) {
                end(s, CallOutcome.SIGNAL_UNAVAILABLE, nowMs, listOf(CallAction.SendHangUp(null)))
            } else {
                Transition(s)
            }
        // Rien n'est encore apparu : "plus de notification" ne veut rien dire ici.
        CallEvent.SignalCallNotificationsGone, CallEvent.ChildAnswered,
        is CallEvent.ChildConfirmedOutgoing, is CallEvent.OutgoingImpossible, is CallEvent.CallEndingSoon -> Transition(s)
    }

    private fun fromIncoming(s: CallState.Incoming, event: CallEvent, nowMs: Long): Transition = when (event) {
        CallEvent.ChildAnswered ->
            // Camera et micro d'abord, puis seulement la reponse de Signal.
            Transition(
                CallState.Connecting(s.callId, s.contact, s.key, s.startedAtMs, nowMs),
                listOf(CallAction.AllowCapture, CallAction.SendAnswer(s.key)),
            )
        CallEvent.ChildDeclined, CallEvent.HangUpRequested ->
            end(s, CallOutcome.DECLINED, nowMs, listOf(CallAction.SendDecline(s.key)))
        is CallEvent.Timeout ->
            if (event.callId == s.callId && event.kind == TimeoutKind.RING) {
                end(s, CallOutcome.NO_ANSWER, nowMs, listOf(CallAction.SendDecline(s.key)))
            } else {
                Transition(s)
            }
        // L'appelant a raccroche avant l'appui de l'enfant.
        CallEvent.SignalCallNotificationsGone -> end(s, CallOutcome.CANCELLED, nowMs)
        // Decroche ailleurs que sur notre bouton vert (ecran de Signal) : on coupe.
        is CallEvent.SignalCallActive -> end(s, CallOutcome.CANCELLED, nowMs, listOf(CallAction.SendHangUp(event.key)))
        is CallEvent.SignalIncomingRinging -> when {
            event.key != s.key -> refuseWhileBusy(s, event.key, event.contact, busyOutcome(event.contact), nowMs)
            // Mise a jour de la meme sonnerie.
            event.contact?.id == s.contact.id -> Transition(s)
            // Meme notification, autre appelant (ou inconnu, ou groupe) : notre appelant est parti.
            else -> end(
                s, CallOutcome.CANCELLED, nowMs,
                listOf(
                    CallAction.SendDecline(s.key),
                    log(nowMs, event.contact, CallDirection.CONTACT_TO_CHILD, CallOutcome.DENIED_BY_RULES),
                ),
            )
        }
        is CallEvent.Denied -> deniedWhileBusy(s, event, nowMs, currentKey = s.key)
        is CallEvent.SignalUnavailable ->
            end(s, CallOutcome.SIGNAL_UNAVAILABLE, nowMs, listOf(CallAction.SendDecline(s.key)))
        is CallEvent.ChildConfirmedOutgoing, is CallEvent.OutgoingImpossible, is CallEvent.CallEndingSoon -> Transition(s)
    }

    private fun fromConnecting(s: CallState.Connecting, event: CallEvent, nowMs: Long): Transition = when (event) {
        is CallEvent.SignalCallActive ->
            Transition(CallState.InCall(s.callId, s.contact, CallDirection.CONTACT_TO_CHILD, event.key, s.startedAtMs, nowMs))
        CallEvent.SignalCallNotificationsGone -> end(s, CallOutcome.CANCELLED, nowMs)
        CallEvent.ChildDeclined, CallEvent.HangUpRequested ->
            end(s, CallOutcome.CANCELLED, nowMs, listOf(CallAction.SendHangUp(s.key)))
        is CallEvent.SignalUnavailable ->
            end(s, CallOutcome.SIGNAL_UNAVAILABLE, nowMs, listOf(CallAction.SendHangUp(s.key)))
        is CallEvent.Timeout ->
            if (event.callId == s.callId && event.kind == TimeoutKind.CONNECT) {
                end(s, CallOutcome.SIGNAL_UNAVAILABLE, nowMs, listOf(CallAction.SendHangUp(s.key)))
            } else {
                Transition(s)
            }
        is CallEvent.SignalIncomingRinging -> when {
            event.key != s.key -> refuseWhileBusy(s, event.key, event.contact, busyOutcome(event.contact), nowMs)
            event.contact?.id == s.contact.id -> Transition(s) // ancienne notification de sonnerie, deja decrochee
            // Meme notification, autre appelant, camera deja ouverte : on coupe tout.
            else -> end(
                s, CallOutcome.CANCELLED, nowMs,
                listOf(
                    CallAction.SendHangUp(s.key),
                    log(nowMs, event.contact, CallDirection.CONTACT_TO_CHILD, CallOutcome.DENIED_BY_RULES),
                ),
            )
        }
        is CallEvent.Denied -> when {
            event.direction != CallDirection.CONTACT_TO_CHILD || event.key != s.key ->
                deniedWhileBusy(s, event, nowMs, currentKey = null)
            event.contact?.id == s.contact.id -> Transition(s) // notre appelant, deja decroche
            else -> end(
                s, CallOutcome.CANCELLED, nowMs,
                listOf(
                    CallAction.SendHangUp(s.key),
                    log(nowMs, event.contact, CallDirection.CONTACT_TO_CHILD, outcomeFor(event.reason)),
                ),
            )
        }
        CallEvent.ChildAnswered, is CallEvent.ChildConfirmedOutgoing, is CallEvent.OutgoingImpossible,
        is CallEvent.CallEndingSoon -> Transition(s)
    }

    private fun fromInCall(s: CallState.InCall, event: CallEvent, nowMs: Long): Transition = when (event) {
        CallEvent.SignalCallNotificationsGone -> end(s, CallOutcome.COMPLETED, nowMs)
        CallEvent.ChildDeclined, CallEvent.HangUpRequested ->
            end(s, CallOutcome.COMPLETED, nowMs, listOf(CallAction.SendHangUp(s.key)))
        is CallEvent.Timeout ->
            if (event.callId == s.callId && event.kind == TimeoutKind.MAX_DURATION) {
                end(s, CallOutcome.TIME_LIMIT, nowMs, listOf(CallAction.SendHangUp(s.key)))
            } else {
                Transition(s)
            }
        is CallEvent.CallEndingSoon ->
            if (event.callId == s.callId) Transition(s, listOf(CallAction.Speak(CALL_ENDING_SOON_TEXT)))
            else Transition(s)
        // Signal a remplace sa notification (autre identifiant) : on suit la plus recente.
        is CallEvent.SignalCallActive -> if (event.key == s.key) Transition(s) else Transition(s.copy(key = event.key))
        // La notification de notre appel est devenue une sonnerie : notre appel est fini.
        is CallEvent.SignalIncomingRinging ->
            if (event.key == s.key) endReplacedByRing(s, event.key, event.contact, CallOutcome.DENIED_BY_RULES, nowMs)
            else refuseWhileBusy(s, event.key, event.contact, busyOutcome(event.contact), nowMs)
        is CallEvent.Denied ->
            if (event.direction == CallDirection.CONTACT_TO_CHILD && event.key == s.key) {
                endReplacedByRing(s, s.key, event.contact, outcomeFor(event.reason), nowMs)
            } else {
                deniedWhileBusy(s, event, nowMs, currentKey = null)
            }
        CallEvent.ChildAnswered, is CallEvent.ChildConfirmedOutgoing, is CallEvent.OutgoingImpossible,
        is CallEvent.SignalUnavailable -> Transition(s)
    }

    private fun endReplacedByRing(s: CallState.InCall, key: String, caller: Contact?, outcome: CallOutcome, nowMs: Long) =
        end(
            s, CallOutcome.COMPLETED, nowMs,
            listOf(CallAction.SendDecline(key), log(nowMs, caller, CallDirection.CONTACT_TO_CHILD, outcome)),
        )

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** End of an active call: capture blocked first, then Signal told, then our screen back. */
    private fun end(from: CallState, outcome: CallOutcome, nowMs: Long, signalActions: List<CallAction> = emptyList()): Transition {
        val (contact, direction, startedAt, connectedAt) = when (from) {
            is CallState.Outgoing -> Quad(from.contact, CallDirection.CHILD_TO_CONTACT, from.startedAtMs, null)
            is CallState.Incoming -> Quad(from.contact, CallDirection.CONTACT_TO_CHILD, from.startedAtMs, null)
            is CallState.Connecting -> Quad(from.contact, CallDirection.CONTACT_TO_CHILD, from.startedAtMs, null)
            is CallState.InCall -> Quad(from.contact, from.direction, from.startedAtMs, from.connectedAtMs)
            is CallState.Idle, is CallState.Ended -> error("end() called without an active call")
        }
        val durationSeconds = connectedAt?.let { ((nowMs - it).coerceAtLeast(0L)) / 1000L } ?: 0L
        val actions = buildList {
            add(CallAction.BlockCapture)
            addAll(signalActions)
            add(CallAction.BringAppToFront)
            add(CallAction.Log(CallLogEntry(startedAt, contact.id, direction, outcome, durationSeconds)))
        }
        return Transition(CallState.Ended(from.callId, contact, outcome), actions)
    }

    private fun deniedOutgoing(
        callId: Long,
        contact: Contact?,
        reason: DenyReason,
        nowMs: Long,
        settings: Settings,
        zone: ZoneId,
    ): Transition = Transition(
        CallState.Ended(callId, contact, CallOutcome.DENIED_BY_RULES),
        listOf(
            CallAction.BlockCapture,
            CallAction.Speak(denyText(contact, reason, settings, nowMs, zone)),
            log(nowMs, contact, CallDirection.CHILD_TO_CONTACT, CallOutcome.DENIED_BY_RULES),
        ),
    )

    /** Refused incoming call while no call is active: declined before any ringing, screen untouched. */
    private fun refuseWhileFree(state: CallState, key: String, contact: Contact?, outcome: CallOutcome, nowMs: Long) =
        Transition(
            state,
            listOf(
                CallAction.BlockCapture,
                CallAction.SendDecline(key),
                log(nowMs, contact, CallDirection.CONTACT_TO_CHILD, outcome),
            ),
        )

    /** Second incoming call during a call: declined, the current call (and its capture) untouched. */
    private fun refuseWhileBusy(state: CallState, key: String, contact: Contact?, outcome: CallOutcome, nowMs: Long) =
        Transition(state, listOf(CallAction.SendDecline(key), log(nowMs, contact, CallDirection.CONTACT_TO_CHILD, outcome)))

    /** Rules refusal while busy: ends the current incoming call if it is about it, else refuses the other one. */
    private fun deniedWhileBusy(state: CallState, event: CallEvent.Denied, nowMs: Long, currentKey: String?): Transition {
        if (event.direction != CallDirection.CONTACT_TO_CHILD) return Transition(state)
        val key = event.key ?: return Transition(state)
        if (currentKey != null && key == currentKey) {
            return end(state, outcomeFor(event.reason), nowMs, listOf(CallAction.SendDecline(key)))
        }
        return refuseWhileBusy(state, key, event.contact, outcomeFor(event.reason), nowMs)
    }

    private fun busyOutcome(contact: Contact?): CallOutcome =
        if (contact == null) CallOutcome.DENIED_BY_RULES else CallOutcome.BUSY

    private fun outcomeFor(reason: DenyReason): CallOutcome =
        if (reason == DenyReason.BUSY) CallOutcome.BUSY else CallOutcome.DENIED_BY_RULES

    private fun log(nowMs: Long, contact: Contact?, direction: CallDirection, outcome: CallOutcome) =
        CallAction.Log(CallLogEntry(nowMs, contact?.id, direction, outcome, 0L))

    /** Last line of defence for the invariants (see the top of this file). */
    private fun guard(old: CallState, event: CallEvent, t: Transition): Transition {
        var actions = t.actions
        val allowPermitted = (event is CallEvent.ChildConfirmedOutgoing && old.isFree && t.state is CallState.Outgoing) ||
            (event is CallEvent.ChildAnswered && old is CallState.Incoming && t.state is CallState.Connecting)
        if (!allowPermitted) {
            actions = actions.filterNot { it == CallAction.AllowCapture }
        } else if (CallAction.AllowCapture in actions && actions.first() != CallAction.AllowCapture) {
            actions = listOf(CallAction.AllowCapture) + actions.filterNot { it == CallAction.AllowCapture }
        }
        val endsCall = (t.state is CallState.Ended || t.state is CallState.Idle) && t.state != old
        val timeoutApplied = event is CallEvent.Timeout && (old.isFree || t.state != old)
        if ((endsCall || timeoutApplied) && CallAction.BlockCapture !in actions) {
            actions = listOf(CallAction.BlockCapture) + actions
        }
        return if (actions === t.actions) t else t.copy(actions = actions)
    }

    private fun hasWindowLaterToday(settings: Settings, nowMs: Long, zone: ZoneId): Boolean {
        val local = Instant.ofEpochMilli(nowMs).atZone(zone)
        val minute = local.hour * 60 + local.minute
        return settings.callWindows[local.dayOfWeek.value].orEmpty()
            .filter(::isValidWindow)
            .any { it.startMinute > minute }
    }

    private fun isValidWindow(w: DailyWindow): Boolean =
        w.startMinute in 0 until 24 * 60 && w.endMinute in 0..24 * 60 && w.startMinute != w.endMinute

    private data class Quad(val contact: Contact, val direction: CallDirection, val startedAt: Long, val connectedAt: Long?)
}
