package fr.tablette.appels.kiosk

import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimCallBlockerTest {

    private val papa = Contact(id = "p", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")

    @Test
    fun ringingSimCallIsRejectedOutsideSetupAndOutsideSignalCalls() {
        assertTrue(SimCallBlocker.shouldReject(simRinging = true, signalSetupOpen = false, engineState = CallUiState.Idle))
        assertTrue(
            SimCallBlocker.shouldReject(true, false, CallUiState.Ended(papa, CallOutcome.COMPLETED)),
        )
    }

    @Test
    fun nothingIsRejectedWhenNotRinging() {
        assertFalse(SimCallBlocker.shouldReject(simRinging = false, signalSetupOpen = false, engineState = CallUiState.Idle))
    }

    @Test
    fun setupModeLetsSignalsVoiceVerificationThrough() {
        assertFalse(SimCallBlocker.shouldReject(simRinging = true, signalSetupOpen = true, engineState = CallUiState.Idle))
    }

    @Test
    fun neverDuringASignalCall() {
        // endCall() agit sur l'appel au premier plan de Telecom : ce pourrait etre l'appel Signal.
        for (state in listOf(CallUiState.Outgoing(papa), CallUiState.Incoming(papa), CallUiState.InCall(papa, 0L))) {
            assertFalse("$state", SimCallBlocker.shouldReject(true, false, state))
        }
    }
}
