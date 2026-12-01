package fr.tablette.appels.ui

import android.view.TextureView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DenyReason
import fr.tablette.appels.core.RegistrationState
import fr.tablette.appels.core.RuleDecision
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.TextMode
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/*
 * Child UI. The child cannot read: every screen = photo or pictogram + colour + voice.
 * Words are a reading aid only. Tap only (no long press, no drag, no swipe).
 *
 * Safety rules kept here:
 * - placeCall() is called ONLY from the green button's onClick on the confirm screen.
 * - answer() is called ONLY from the green button's onClick on the incoming screen.
 * - Video views are handed to the engine only in the InCall state (after the ZRTP gate).
 */

const val MAX_TILES = 6
private const val NO_NETWORK_GRACE_MS = 20_000L
private const val NO_NETWORK_VOICE_INTERVAL_MS = 60_000L
private const val LOW_BATTERY_VOICE_INTERVAL_MS = 10 * 60_000L
private const val CONFIRM_TIMEOUT_MS = 30_000L
private const val AFTER_TAP_TIMEOUT_MS = 5_000L
private const val ENDED_MIN_MS = 3_000L
private const val ENDED_MAX_EXTRA_MS = 6_000L

/** Root of the child UI, driven by the call engine state. */
@Composable
fun ChildRoot() {
    val engine = AppGraph.callEngine
    val state by engine.state.collectAsStateWithLifecycle()
    val registration by engine.registration.collectAsStateWithLifecycle()
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()

    var confirmingId by remember { mutableStateOf<String?>(null) }
    var lastDirection by remember { mutableStateOf(CallDirection.CHILD_TO_CONTACT) }
    var lastEnded by remember { mutableStateOf<CallUiState.Ended?>(null) }
    var finishedEnded by remember { mutableStateOf<CallUiState.Ended?>(null) }
    val noNetworkThrottle = remember { VoiceThrottle(NO_NETWORK_VOICE_INTERVAL_MS) }
    val batteryThrottle = remember { VoiceThrottle(LOW_BATTERY_VOICE_INTERVAL_MS) }

    LaunchedEffect(state) {
        when (val s = state) {
            is CallUiState.Outgoing -> {
                lastDirection = CallDirection.CHILD_TO_CONTACT
                confirmingId = null
                lastEnded = null
            }
            is CallUiState.Incoming -> {
                lastDirection = CallDirection.CONTACT_TO_CHILD
                confirmingId = null
                lastEnded = null
            }
            is CallUiState.Verifying -> {
                lastDirection = s.direction
                confirmingId = null
                lastEnded = null
            }
            is CallUiState.InCall -> {
                confirmingId = null
                lastEnded = null
            }
            is CallUiState.Ended -> {
                lastEnded = s
                confirmingId = null
            }
            CallUiState.Idle -> Unit
        }
    }

    Box(Modifier.fillMaxSize().background(KidColors.Background)) {
        val s = state
        // L'ecran de fin reste 3 s au moins, meme si le moteur repasse a Idle plus tot.
        val ended = (s as? CallUiState.Ended) ?: (if (s is CallUiState.Idle) lastEnded else null)
        when {
            s is CallUiState.Outgoing -> OutgoingScreen(s.contact, settings.textMode)
            s is CallUiState.Incoming -> IncomingScreen(s.contact, settings.textMode)
            s is CallUiState.Verifying -> VerifyingScreen(s.contact, settings.textMode)
            s is CallUiState.InCall -> InCallScreen(s, settings.maxCallMinutes)
            ended != null && ended !== finishedEnded ->
                EndedScreen(ended, lastDirection, settings.textMode, onFinished = { finishedEnded = ended })
            else -> IdleContent(
                registration = registration,
                contacts = contacts,
                settings = settings,
                confirmingId = confirmingId,
                onConfirmingChange = { confirmingId = it },
                onCallTapped = { lastDirection = CallDirection.CHILD_TO_CONTACT },
                noNetworkThrottle = noNetworkThrottle,
                batteryThrottle = batteryThrottle,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Idle: home, confirmation, no network
// ---------------------------------------------------------------------------

@Composable
private fun IdleContent(
    registration: RegistrationState,
    contacts: List<Contact>,
    settings: Settings,
    confirmingId: String?,
    onConfirmingChange: (String?) -> Unit,
    onCallTapped: () -> Unit,
    noNetworkThrottle: VoiceThrottle,
    batteryThrottle: VoiceThrottle,
) {
    val showNoNetwork = rememberShowNoNetwork(registration)
    val batteryLow = rememberBatteryLow()
    val confirming = confirmingId?.let { id -> contacts.firstOrNull { it.id == id } }

    LaunchedEffect(showNoNetwork) {
        if (showNoNetwork) onConfirmingChange(null)
    }
    LaunchedEffect(batteryLow) {
        if (batteryLow && confirmingId == null && batteryThrottle.ready()) {
            AppGraph.prompts.play(null, Voice.LOW_BATTERY)
        }
    }
    val onBatteryTap = { AppGraph.prompts.play(null, Voice.LOW_BATTERY) }

    when {
        showNoNetwork -> NoNetworkScreen(noNetworkThrottle, batteryLow, onBatteryTap)
        confirming != null -> ConfirmScreen(
            contact = confirming,
            mode = settings.textMode,
            onBack = { onConfirmingChange(null) },
            onCallTapped = onCallTapped,
        )
        else -> HomeScreen(
            contacts = contacts,
            settings = settings,
            batteryLow = batteryLow,
            onBatteryTap = onBatteryTap,
            onOpenConfirm = { onConfirmingChange(it.id) },
        )
    }
}

/** No-network screen only after a grace period (registration takes a few seconds at start-up). */
@Composable
private fun rememberShowNoNetwork(registration: RegistrationState): Boolean {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(registration) {
        if (registration == RegistrationState.OK) {
            show = false
            return@LaunchedEffect
        }
        if (registration != RegistrationState.FAILED) delay(NO_NETWORK_GRACE_MS)
        show = true
    }
    return show
}

@Composable
private fun HomeScreen(
    contacts: List<Contact>,
    settings: Settings,
    batteryLow: Boolean,
    onBatteryTap: () -> Unit,
    onOpenConfirm: (Contact) -> Unit,
) {
    val nowMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    val rules = AppGraph.rules
    // settings en cle : recalcul immediat quand un parent change les horaires ou la pause.
    val asleep = remember(nowMs, settings) { !rules.isInCallHours(nowMs) || rules.isPaused(nowMs) }
    val visible = contacts.filter { it.childCanCall }.sortedBy { it.position }.take(MAX_TILES)

    val onTileTap: (Contact) -> Unit = { contact ->
        val now = System.currentTimeMillis()
        if (asleep) {
            // Tuile grisee : seulement l'explication vocale.
            val reason = if (rules.isPaused(now)) DenyReason.PAUSED else DenyReason.OUTSIDE_CALL_HOURS
            AppGraph.prompts.play(null, denyVoice(contact, reason, settings, now))
        } else {
            when (val decision = rules.canChildCall(contact, now)) {
                RuleDecision.Allow -> onOpenConfirm(contact)
                is RuleDecision.Deny ->
                    AppGraph.prompts.play(null, denyVoice(contact, decision.reason, settings, now))
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        if (batteryLow) {
            Box(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentAlignment = Alignment.Center) {
                LowBatteryBadge(onTap = onBatteryTap)
            }
        }
        if (visible.isEmpty()) {
            EmptyHome(Modifier.weight(1f).fillMaxWidth())
        } else {
            TileGrid(visible, asleep, settings.textMode, onTileTap, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun TileGrid(
    visible: List<Contact>,
    asleep: Boolean,
    mode: TextMode,
    onTileTap: (Contact) -> Unit,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier) {
        val (rows, cols) = homeGridShape(visible.size, landscape = maxWidth >= maxHeight)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            for (r in 0 until rows) {
                Row(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    for (c in 0 until cols) {
                        val i = r * cols + c
                        if (i < visible.size) {
                            val contact = visible[i]
                            ContactTile(
                                contact = contact,
                                asleep = asleep,
                                mode = mode,
                                onTap = { onTileTap(contact) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactTile(
    contact: Contact,
    asleep: Boolean,
    mode: TextMode,
    onTap: () -> Unit,
    modifier: Modifier,
) {
    val word = if (asleep) displayWord(Words.SLEEP, mode) else displayWord(contact, mode)
    BoxWithConstraints(
        modifier
            .clip(RoundedCornerShape(32.dp))
            .background(if (asleep) KidColors.TileAsleep else KidColors.Tile)
            .clickable(onClick = onTap)
            .padding(16.dp),
    ) {
        val wordHeight: Dp = maxHeight * 0.22f
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                ContactPhoto(
                    contact = contact,
                    greyed = asleep,
                    badge = if (asleep) ({ MoonPictogram(Modifier.fillMaxSize()) }) else null,
                )
            }
            if (word != null) {
                BigWord(
                    word = word,
                    color = if (asleep) KidColors.WordAsleep else KidColors.Word,
                    modifier = Modifier.fillMaxWidth().height(wordHeight),
                )
            }
        }
    }
}

/** No contact yet: nothing the child can do. Short hint for the adults. */
@Composable
private fun EmptyHome(modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        MoonPictogram(Modifier.size(200.dp))
        Text(
            text = "Aucun contact. Un parent doit ouvrir le mode administrateur.",
            color = KidColors.WordAsleep,
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 24.dp),
        )
    }
}

@Composable
private fun NoNetworkScreen(throttle: VoiceThrottle, batteryLow: Boolean, onBatteryTap: () -> Unit) {
    val replay = {
        if (throttle.ready()) AppGraph.prompts.play(null, Voice.NO_NETWORK)
    }
    LaunchedEffect(Unit) { replay() }
    Box(Modifier.fillMaxSize().clickable(onClick = replay), contentAlignment = Alignment.Center) {
        NoNetworkPictogram(Modifier.fillMaxSize(0.6f))
        if (batteryLow) {
            LowBatteryBadge(onTap = onBatteryTap, modifier = Modifier.align(Alignment.TopCenter).padding(24.dp))
        }
    }
}

@Composable
private fun ConfirmScreen(
    contact: Contact,
    mode: TextMode,
    onBack: () -> Unit,
    onCallTapped: () -> Unit,
) {
    var speaking by remember { mutableStateOf(false) }
    var tapped by remember { mutableStateOf(false) }
    val playPrompt = {
        speaking = true
        AppGraph.prompts.play(contact.promptConfirmPath, Voice.confirm(contact.displayName)) { speaking = false }
    }
    DisposableEffect(contact.id) {
        playPrompt()
        onDispose { AppGraph.prompts.stop() }
    }
    // Sans appui pendant 30 s, retour a l'accueil. Apres l'appui vert, l'ecran change avec l'etat du moteur.
    LaunchedEffect(contact.id, tapped) {
        delay(if (tapped) AFTER_TAP_TIMEOUT_MS else CONFIRM_TIMEOUT_MS)
        onBack()
    }

    val word = displayWord(contact, mode)
    val callWord = displayWord(Words.CALL, mode)

    BoxWithConstraints(Modifier.fillMaxSize().padding(32.dp)) {
        val landscape = maxWidth >= maxHeight
        val photoPart: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // Toucher la photo fait reentendre la question.
                    ContactPhoto(contact, Modifier.clip(CircleShape).clickable(onClick = playPrompt))
                }
                if (word != null) {
                    BigWord(word, Modifier.fillMaxWidth().height(110.dp), highlighted = speaking)
                }
            }
        }
        val callPart: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                BigRoundButton(
                    color = KidColors.Green,
                    enabled = !tapped,
                    onClick = {
                        if (!tapped) {
                            tapped = true
                            AppGraph.prompts.stop()
                            onCallTapped()
                            // Seul endroit de l'application qui lance un appel de l'enfant.
                            AppGraph.callEngine.placeCall(contact)
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    HandsetPictogram(Modifier.fillMaxSize(0.55f))
                }
                if (callWord != null) {
                    BigWord(callWord, Modifier.fillMaxWidth().height(90.dp), color = KidColors.Green)
                }
            }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                photoPart(Modifier.weight(1f).fillMaxHeight())
                callPart(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                photoPart(Modifier.weight(1f).fillMaxWidth())
                callPart(Modifier.weight(1f).fillMaxWidth())
            }
        }
        // Decale du coin pour ne pas tomber dans la zone du geste cache (72 dp).
        BackButton(onClick = onBack, modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp))
    }
}

/** Small grey back button (still big enough for a small finger). */
@Composable
private fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(110.dp)
            .clip(CircleShape)
            .background(KidColors.BackGrey)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BackArrowPictogram(Modifier.fillMaxSize(0.6f))
    }
}

// ---------------------------------------------------------------------------
// Call states
// ---------------------------------------------------------------------------

@Composable
private fun OutgoingScreen(contact: Contact, mode: TextMode) {
    val transition = rememberInfiniteTransition(label = "outgoing")
    val scale by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 800), RepeatMode.Reverse),
        label = "pulse",
    )
    CallLayout(
        contact = contact,
        mode = mode,
        photoModifier = Modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        actions = { m -> HangUpButton(m) },
    )
}

@Composable
private fun IncomingScreen(contact: Contact, mode: TextMode) {
    var speaking by remember { mutableStateOf(false) }
    var acted by remember(contact.id) { mutableStateOf(false) }
    DisposableEffect(contact.id) {
        speaking = true
        AppGraph.prompts.play(contact.promptIncomingPath, Voice.incoming(contact.displayName)) { speaking = false }
        onDispose { AppGraph.prompts.stop() }
    }
    val word = displayWord(contact, mode)

    BoxWithConstraints(Modifier.fillMaxSize().padding(32.dp)) {
        val landscape = maxWidth >= maxHeight
        val red: @Composable (Modifier) -> Unit = { m ->
            BigRoundButton(
                color = KidColors.Red,
                enabled = !acted,
                onClick = {
                    if (!acted) {
                        acted = true
                        AppGraph.callEngine.decline()
                    }
                },
                modifier = m,
            ) { HandsetPictogram(Modifier.fillMaxSize(0.55f), hangUp = true) }
        }
        val green: @Composable (Modifier) -> Unit = { m ->
            BigRoundButton(
                color = KidColors.Green,
                enabled = !acted,
                onClick = {
                    if (!acted) {
                        acted = true
                        AppGraph.prompts.stop()
                        // Seul endroit de l'application qui decroche : l'appui de l'enfant.
                        AppGraph.callEngine.answer()
                    }
                },
                modifier = m,
            ) { HandsetPictogram(Modifier.fillMaxSize(0.55f)) }
        }
        val caller: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ContactPhoto(contact)
                }
                if (word != null) BigWord(word, Modifier.fillMaxWidth().height(110.dp), highlighted = speaking)
            }
        }
        if (landscape) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                red(Modifier.weight(1f).fillMaxHeight())
                caller(Modifier.weight(1.3f).fillMaxHeight())
                green(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                caller(Modifier.weight(1.3f).fillMaxWidth())
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    red(Modifier.weight(1f).fillMaxHeight())
                    green(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun VerifyingScreen(contact: Contact, mode: TextMode) {
    // Camera et micro restent fermes : on attend la verification ZRTP.
    CallLayout(
        contact = contact,
        mode = mode,
        photoOverlay = {
            CircularProgressIndicator(
                modifier = Modifier.fillMaxSize(),
                color = KidColors.Green,
                strokeWidth = 14.dp,
            )
        },
        actions = { m -> HangUpButton(m) },
    )
}

@Composable
private fun InCallScreen(state: CallUiState.InCall, maxCallMinutes: Int) {
    val context = LocalContext.current
    val remote = remember { TextureView(context) }
    val preview = remember { TextureView(context) }
    DisposableEffect(remote, preview) {
        AppGraph.callEngine.setVideoViews(remote, preview)
        onDispose { AppGraph.callEngine.setVideoViews(null, null) }
    }
    // Avertissement vocal une minute avant la duree maximale.
    LaunchedEffect(state.startedAtEpochMs, maxCallMinutes) {
        if (maxCallMinutes < 2) return@LaunchedEffect
        val warnAt = state.startedAtEpochMs + (maxCallMinutes - 1) * 60_000L
        val wait = warnAt - System.currentTimeMillis()
        if (wait > 0) {
            delay(wait)
            AppGraph.prompts.play(null, Voice.CALL_ENDING_SOON)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth >= maxHeight
        AndroidView(factory = { remote }, modifier = Modifier.fillMaxSize())
        AndroidView(
            factory = { preview },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .fillMaxWidth(if (landscape) 0.22f else 0.30f)
                .aspectRatio(if (landscape) 4f / 3f else 3f / 4f)
                .clip(RoundedCornerShape(16.dp)),
        )
        // Pictogramme "camera allumee", toujours visible pendant l'appel.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(16.dp)
                .size(130.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(KidColors.White.copy(alpha = 0.88f))
                .padding(12.dp),
        ) {
            CameraOnPictogram(Modifier.fillMaxSize())
        }
        HangUpButton(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp)
                .size(if (landscape) maxHeight * 0.32f else maxWidth * 0.36f),
        )
    }
}

@Composable
private fun EndedScreen(
    ended: CallUiState.Ended,
    direction: CallDirection,
    mode: TextMode,
    onFinished: () -> Unit,
) {
    LaunchedEffect(ended) {
        var voiceDone = false
        val text = Voice.ended(ended.contact?.displayName, ended.outcome, direction)
        if (text != null) AppGraph.prompts.play(null, text) { voiceDone = true } else voiceDone = true
        delay(ENDED_MIN_MS)
        val deadline = System.currentTimeMillis() + ENDED_MAX_EXTRA_MS
        while (!voiceDone && System.currentTimeMillis() < deadline) delay(200)
        onFinished()
    }
    val contact = ended.contact
    Column(
        Modifier.fillMaxSize().padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val badge: (@Composable () -> Unit)? =
                if (ended.outcome == CallOutcome.NETWORK_ERROR) ({ NoNetworkPictogram(Modifier.fillMaxSize()) }) else null
            if (contact != null) ContactPhoto(contact, badge = badge) else UnknownPhoto()
        }
        val word = contact?.let { displayWord(it, mode) }
        if (word != null) BigWord(word, Modifier.fillMaxWidth().height(110.dp))
    }
}

/** Common layout of Outgoing / Verifying: photo + word, and the actions beside or below. */
@Composable
private fun CallLayout(
    contact: Contact,
    mode: TextMode,
    photoModifier: Modifier = Modifier,
    photoOverlay: (@Composable () -> Unit)? = null,
    actions: @Composable (Modifier) -> Unit,
) {
    val word = displayWord(contact, mode)
    BoxWithConstraints(Modifier.fillMaxSize().padding(32.dp)) {
        val landscape = maxWidth >= maxHeight
        val caller: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
                        ContactPhoto(contact, photoModifier.padding(20.dp))
                        if (photoOverlay != null) photoOverlay()
                    }
                }
                if (word != null) BigWord(word, Modifier.fillMaxWidth().height(110.dp))
            }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                caller(Modifier.weight(1.5f).fillMaxHeight())
                actions(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                caller(Modifier.weight(1.5f).fillMaxWidth())
                actions(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

/** The one big red button: hangs up (or cancels an outgoing call). */
@Composable
private fun HangUpButton(modifier: Modifier = Modifier) {
    var tapped by remember { mutableStateOf(false) }
    BigRoundButton(
        color = KidColors.Red,
        enabled = !tapped,
        onClick = {
            if (!tapped) {
                tapped = true
                AppGraph.callEngine.hangUp()
            }
        },
        modifier = modifier,
    ) {
        HandsetPictogram(Modifier.fillMaxSize(0.55f), hangUp = true)
    }
}

// ---------------------------------------------------------------------------
// Pure helpers (unit tested)
// ---------------------------------------------------------------------------

/** Grid shape (rows to columns) for [count] tiles: 2 x 3 in landscape, 3 x 2 in portrait. */
internal fun homeGridShape(count: Int, landscape: Boolean): Pair<Int, Int> {
    val n = count.coerceIn(1, MAX_TILES)
    return if (landscape) {
        when (n) {
            1 -> 1 to 1
            2 -> 1 to 2
            3 -> 1 to 3
            4 -> 2 to 2
            else -> 2 to 3
        }
    } else {
        when (n) {
            1 -> 1 to 1
            2 -> 2 to 1
            3, 4 -> 2 to 2
            else -> 3 to 2
        }
    }
}

/** True if a call window still starts later today (then the voice says "plus tard", else "demain"). */
internal fun hasWindowLaterToday(settings: Settings, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val minute = now.hour * 60 + now.minute
    return settings.callWindows[now.dayOfWeek.value].orEmpty().any { it.startMinute > minute }
}

internal fun denyVoice(contact: Contact, reason: DenyReason, settings: Settings, nowMs: Long): String =
    when (reason) {
        DenyReason.OUTSIDE_CALL_HOURS ->
            Voice.sleeping(contact.displayName, tomorrow = !hasWindowLaterToday(settings, nowMs))
        DenyReason.PAUSED -> Voice.paused(contact.displayName)
        DenyReason.TOO_MANY_ATTEMPTS -> Voice.tooManyAttempts(contact.displayName)
        else -> Voice.cannotCallNow(contact.displayName)
    }
