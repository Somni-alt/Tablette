package fr.tablette.appels.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Parent codes: numeric keypad, 6 to 12 digits.
 * The PIN itself is never logged and only lives in memory while it is typed.
 */

const val PIN_MIN_LENGTH = 6
const val PIN_MAX_LENGTH = 12

fun isValidPinFormat(pin: String): Boolean =
    pin.length in PIN_MIN_LENGTH..PIN_MAX_LENGTH && pin.all { it in '0'..'9' }

/** Rejects codes that are too easy to guess: one repeated digit, or a straight run (123456, 987654). */
fun isTooSimplePin(pin: String): Boolean {
    if (pin.length < 2) return true
    if (pin.all { it == pin[0] }) return true
    val steps = pin.zipWithNext { a, b -> b - a }.toSet()
    return steps == setOf(1) || steps == setOf(-1)
}

fun formatDuration(ms: Long): String {
    val total = (ms + 999) / 1000
    val minutes = total / 60
    val seconds = total % 60
    return if (minutes > 0) "$minutes min ${seconds.toString().padStart(2, '0')} s" else "$seconds s"
}

/**
 * Full-screen PIN entry shown after the hidden gesture.
 * First run (no PIN yet): creates PARENT_A's code (typed twice). Otherwise: verifies a code.
 */
@Composable
fun PinEntryScreen(onSuccess: (AdminSlot) -> Unit, onCancel: () -> Unit) {
    val pins = AppGraph.pins
    val firstRun = remember { runCatching { !pins.hasAnyPin() }.getOrDefault(false) }
    val currentOnCancel by rememberUpdatedState(onCancel)

    LaunchedEffect(Unit) {
        UserActivity.touch()
        while (true) {
            delay(5_000)
            if (UserActivity.idleMs() > PIN_IDLE_TIMEOUT_MS) {
                currentOnCancel()
                break
            }
        }
    }
    BackHandler { onCancel() }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
    ) {
        if (firstRun) {
            FirstPinFlow(onSuccess, onCancel)
        } else {
            PinVerifyFlow(onSuccess, onCancel)
        }
    }
}

@Composable
private fun FirstPinFlow(onSuccess: (AdminSlot) -> Unit, onCancel: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    PinCreateFlow(
        title = "Premier démarrage : code du parent A",
        busy = busy,
        externalError = failure,
        onCancel = onCancel,
        onCreated = { pin ->
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.Default) {
                    runCatching { AppGraph.pins.setPin(AdminSlot.PARENT_A, pin) }
                        .onFailure { Log.e("Tablette/Pin", "setPin failed", it) }
                        .isSuccess
                }
                busy = false
                if (ok) {
                    adminLog(AdminSlot.PARENT_A.name, "pin_created", "premier code du parent A")
                    adminLog(AdminSlot.PARENT_A.name, "admin_enter")
                    onSuccess(AdminSlot.PARENT_A)
                } else {
                    failure = "Impossible d'enregistrer le code. Réessayez."
                }
            }
        },
    )
}

@Composable
private fun PinVerifyFlow(onSuccess: (AdminSlot) -> Unit, onCancel: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val lockoutMs by produceState(initialValue = 0L) {
        while (true) {
            value = runCatching { AppGraph.pins.lockoutRemainingMs() }.getOrDefault(0L)
            delay(500)
        }
    }
    val locked = lockoutMs > 0
    PinPad(
        title = "Code parent",
        message = when {
            locked -> "Trop d'essais. Réessayez dans ${formatDuration(lockoutMs)}"
            error != null -> error
            else -> "Entrez votre code (6 à 12 chiffres)"
        },
        isError = locked || error != null,
        enabled = !busy && !locked,
        onCancel = onCancel,
        onSubmit = { pin ->
            busy = true
            scope.launch {
                // Le hachage du code peut prendre un moment : hors du fil principal.
                val slot = withContext(Dispatchers.Default) {
                    runCatching { AppGraph.pins.verify(pin) }.getOrNull()
                }
                busy = false
                if (slot != null) {
                    adminLog(slot.name, "admin_enter")
                    onSuccess(slot)
                } else {
                    error = "Code incorrect"
                    adminLog("inconnu", "pin_failed")
                }
            }
        },
    )
}

/**
 * Two-step creation of a code (typed twice). [onCreated] receives the confirmed code.
 * Used for PARENT_A at first run and for PARENT_B in the admin mode.
 */
@Composable
fun PinCreateFlow(
    title: String,
    onCreated: (String) -> Unit,
    onCancel: () -> Unit,
    busy: Boolean = false,
    externalError: String? = null,
    cancelLabel: String = "Retour",
) {
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val step1 = first == null
    PinPad(
        title = if (step1) title else "Confirmez le code",
        message = error ?: externalError
            ?: if (step1) "Choisissez un code de 6 à 12 chiffres" else "Tapez le même code une seconde fois",
        isError = error != null || externalError != null,
        enabled = !busy,
        cancelLabel = cancelLabel,
        onCancel = onCancel,
        onSubmit = { pin ->
            val firstPin = first
            when {
                firstPin == null && isTooSimplePin(pin) -> error = "Code trop simple, choisissez-en un autre"
                firstPin == null -> {
                    first = pin
                    error = null
                }
                pin == firstPin -> {
                    first = null
                    error = null
                    onCreated(pin)
                }
                else -> {
                    first = null
                    error = "Les deux codes sont différents. Recommencez."
                }
            }
        },
    )
}

/** Numeric keypad with masked dots. Calls [onSubmit] with a 6 to 12 digit code, then clears it. */
@Composable
fun PinPad(
    title: String,
    message: String?,
    isError: Boolean,
    enabled: Boolean,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    cancelLabel: String = "Retour",
) {
    var pin by remember { mutableStateOf("") }
    val onDigit: (Char) -> Unit = { d ->
        UserActivity.touch()
        if (pin.length < PIN_MAX_LENGTH) pin += d
    }
    val onDelete = {
        UserActivity.touch()
        pin = pin.dropLast(1)
    }
    val onValidate = {
        if (isValidPinFormat(pin)) {
            val typed = pin
            pin = ""
            onSubmit(typed)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().padding(24.dp)) {
        val landscape = maxWidth >= maxHeight
        val info: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(title, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                PinDots(pin.length)
                Spacer(Modifier.height(24.dp))
                Text(
                    text = message.orEmpty(),
                    fontSize = 20.sp,
                    textAlign = TextAlign.Center,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(32.dp))
                OutlinedButton(onClick = onCancel) { Text(cancelLabel, fontSize = 20.sp) }
            }
        }
        val keys: @Composable (Modifier) -> Unit = { m ->
            Keypad(
                enabled = enabled,
                canValidate = isValidPinFormat(pin),
                onDigit = onDigit,
                onDelete = onDelete,
                onValidate = onValidate,
                modifier = m,
            )
        }
        if (landscape) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                info(Modifier.weight(1f).fillMaxHeight())
                keys(Modifier.weight(1f).fillMaxHeight().widthIn(max = 560.dp))
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                info(Modifier.fillMaxWidth())
                keys(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PinDots(count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(maxOf(PIN_MIN_LENGTH, count)) { i ->
            val filled = i < count
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background)
                    .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun Keypad(
    enabled: Boolean,
    canValidate: Boolean,
    onDigit: (Char) -> Unit,
    onDelete: () -> Unit,
    onValidate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = listOf("123", "456", "789")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in rows) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (d in row) {
                    PadKey(d.toString(), enabled, Modifier.weight(1f).fillMaxHeight()) { onDigit(d) }
                }
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PadKey("Effacer", enabled, Modifier.weight(1f).fillMaxHeight(), fontSize = 18) { onDelete() }
            PadKey("0", enabled, Modifier.weight(1f).fillMaxHeight()) { onDigit('0') }
            PadKey("Valider", enabled && canValidate, Modifier.weight(1f).fillMaxHeight(), fontSize = 18) { onValidate() }
        }
    }
}

@Composable
private fun PadKey(label: String, enabled: Boolean, modifier: Modifier, fontSize: Int = 30, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    ) {
        Text(label, fontSize = fontSize.sp)
    }
}
