package fr.tablette.appels.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallUiState

private sealed interface RootScreen {
    data object Child : RootScreen
    data object Pin : RootScreen
    data class Admin(val slot: AdminSlot) : RootScreen
}

/**
 * Switches between the child UI, the PIN screen and the admin UI.
 * The hidden corner gesture is only active while no call is in progress.
 * A call (incoming above all) always brings the child UI back, so the child can answer.
 */
@Composable
fun AppRoot(activity: Activity) {
    var screen by remember { mutableStateOf<RootScreen>(RootScreen.Child) }
    val callState by AppGraph.callEngine.state.collectAsStateWithLifecycle()

    LaunchedEffect(callState) {
        val inCall = callState is CallUiState.Incoming || callState is CallUiState.Outgoing ||
            callState is CallUiState.InCall
        if (inCall && screen != RootScreen.Child) {
            (screen as? RootScreen.Admin)?.let { adminLog(it.slot.name, "admin_exit", "appel en cours") }
            screen = RootScreen.Child
        }
    }

    when (val s = screen) {
        RootScreen.Child -> HiddenCornerGesture(
            enabled = callState is CallUiState.Idle,
            onTriggered = { screen = RootScreen.Pin },
        ) {
            ChildRoot()
        }
        RootScreen.Pin -> PinEntryScreen(
            onSuccess = { slot -> screen = RootScreen.Admin(slot) },
            onCancel = { screen = RootScreen.Child },
        )
        is RootScreen.Admin -> AdminRoot(
            slot = s.slot,
            activity = activity,
            onExit = { screen = RootScreen.Child },
        )
    }
}

/**
 * Shown when the app could not assemble its modules (AppGraph not initialised): the "not ready"
 * pictogram for the child (no voice: the voice module may be missing) and a hint for the adults.
 */
@Composable
fun NotReadyScreen() {
    Column(
        Modifier.fillMaxSize().background(KidColors.Background).padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        NotReadyPictogram(Modifier.size(260.dp).padding(bottom = 24.dp))
        Text(
            text = "La tablette n'a pas pu démarrer. Redémarrez-la ; si le problème continue, " +
                "réinstallez l'application.",
            fontSize = 20.sp,
            textAlign = TextAlign.Center,
            color = KidColors.Word,
        )
    }
}
