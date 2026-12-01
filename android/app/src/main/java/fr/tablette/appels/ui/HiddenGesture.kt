package fr.tablette.appels.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Hidden entry to the admin mode: tap the four screen corners in order
 * top-left, top-right, bottom-right, bottom-left, within 6 seconds. Then the PIN is asked.
 */

enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT }

/** Pure state machine of the corner sequence (unit tested). */
class CornerSequence(private val windowMs: Long = 6_000L) {
    private val expected = listOf(Corner.TOP_LEFT, Corner.TOP_RIGHT, Corner.BOTTOM_RIGHT, Corner.BOTTOM_LEFT)
    private var index = 0
    private var startedAtMs = 0L

    /** Returns true when the full sequence has just been completed. */
    fun onCorner(corner: Corner, nowMs: Long): Boolean {
        if (index > 0 && nowMs - startedAtMs > windowMs) index = 0
        if (corner == expected[index]) {
            if (index == 0) startedAtMs = nowMs
            index++
            if (index == expected.size) {
                index = 0
                return true
            }
        } else {
            // Mauvais coin : on recommence (ce coin peut etre le debut d'une nouvelle sequence).
            index = 0
            if (corner == expected[0]) {
                startedAtMs = nowMs
                index = 1
            }
        }
        return false
    }

    fun reset() {
        index = 0
    }
}

/** Which corner zone contains (x, y), or null. */
fun cornerAt(x: Float, y: Float, width: Float, height: Float, zone: Float): Corner? {
    val left = x <= zone
    val right = x >= width - zone
    val top = y <= zone
    val bottom = y >= height - zone
    return when {
        top && left -> Corner.TOP_LEFT
        top && right -> Corner.TOP_RIGHT
        bottom && right -> Corner.BOTTOM_RIGHT
        bottom && left -> Corner.BOTTOM_LEFT
        else -> null
    }
}

/**
 * Wraps the child UI with four invisible corner zones of [zoneSize].
 *
 * The zones watch touches in the Initial pass, before the child UI. A touch that starts in a
 * corner zone is consumed (the child UI does not react to it); every other touch goes through
 * untouched. Nothing is drawn.
 */
@Composable
fun HiddenCornerGesture(
    enabled: Boolean,
    onTriggered: () -> Unit,
    modifier: Modifier = Modifier,
    zoneSize: Dp = 72.dp,
    content: @Composable () -> Unit,
) {
    val currentOnTriggered by rememberUpdatedState(onTriggered)
    val gestureModifier = if (!enabled) Modifier else Modifier.pointerInput(zoneSize) {
        val sequence = CornerSequence()
        val zonePx = zoneSize.toPx()
        val swallowed = mutableSetOf<PointerId>()
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                for (change in event.changes) {
                    if (change.changedToDownIgnoreConsumed()) {
                        val corner = cornerAt(
                            change.position.x, change.position.y,
                            size.width.toFloat(), size.height.toFloat(), zonePx,
                        )
                        if (corner != null) {
                            change.consume()
                            swallowed += change.id
                            if (sequence.onCorner(corner, change.uptimeMillis)) currentOnTriggered()
                        }
                    } else if (change.id in swallowed) {
                        // Mouvements et relachement d'un appui dans un coin : avales aussi.
                        change.consume()
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) swallowed -= change.id
                    }
                }
            }
        }
    }
    Box(modifier.fillMaxSize().then(gestureModifier)) {
        content()
    }
}
