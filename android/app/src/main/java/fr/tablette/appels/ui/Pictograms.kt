package fr.tablette.appels.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.cos
import kotlin.math.sin

/*
 * Pictograms drawn with Canvas (no image resources, no icon library).
 * Every drawing works in a square of side s centred in the available space.
 */

/** Square drawing area: origin (ox, oy) and side s. */
private class Square(val ox: Float, val oy: Float, val s: Float) {
    fun p(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)
    fun sz(w: Float, h: Float) = Size(w * s, h * s)
}

private fun DrawScope.square(): Square {
    val s = size.minDimension
    return Square((size.width - s) / 2f, (size.height - s) / 2f, s)
}

/** Crescent moon in a night sky: "asleep / not now" (quiet hours, pause). */
@Composable
fun MoonPictogram(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val q = square()
        drawCircle(KidColors.NightSky, radius = q.s / 2f, center = q.p(0.5f, 0.5f))
        val outer = Path().apply { addOval(Rect(q.p(0.44f, 0.52f), q.s * 0.30f)) }
        val cut = Path().apply { addOval(Rect(q.p(0.58f, 0.42f), q.s * 0.26f)) }
        val crescent = Path().apply { op(outer, cut, PathOperation.Difference) }
        drawPath(crescent, KidColors.Moon)
        drawCircle(KidColors.Moon, radius = q.s * 0.035f, center = q.p(0.70f, 0.28f))
        drawCircle(KidColors.Moon, radius = q.s * 0.025f, center = q.p(0.78f, 0.60f))
        drawCircle(KidColors.Moon, radius = q.s * 0.02f, center = q.p(0.30f, 0.22f))
    }
}

/** Grey cloud crossed out in red: "no network". */
@Composable
fun NoNetworkPictogram(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val q = square()
        val c = KidColors.Cloud
        drawCircle(c, radius = q.s * 0.17f, center = q.p(0.32f, 0.56f))
        drawCircle(c, radius = q.s * 0.23f, center = q.p(0.53f, 0.46f))
        drawCircle(c, radius = q.s * 0.15f, center = q.p(0.73f, 0.58f))
        drawRoundRect(
            c,
            topLeft = q.p(0.17f, 0.56f),
            size = q.sz(0.70f, 0.17f),
            cornerRadius = CornerRadius(q.s * 0.085f),
        )
        val stroke = q.s * 0.09f
        drawLine(KidColors.Cross, q.p(0.18f, 0.18f), q.p(0.82f, 0.82f), stroke, StrokeCap.Round)
        drawLine(KidColors.Cross, q.p(0.82f, 0.18f), q.p(0.18f, 0.82f), stroke, StrokeCap.Round)
    }
}

/** Electric plug with its cable: "plug me in" (low battery). */
@Composable
fun PlugPictogram(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val q = square()
        val dark = KidColors.Plug
        // Broches
        drawRoundRect(dark, q.p(0.37f, 0.08f), q.sz(0.08f, 0.22f), CornerRadius(q.s * 0.02f))
        drawRoundRect(dark, q.p(0.55f, 0.08f), q.sz(0.08f, 0.22f), CornerRadius(q.s * 0.02f))
        // Corps et repere orange
        drawRoundRect(dark, q.p(0.26f, 0.28f), q.sz(0.48f, 0.32f), CornerRadius(q.s * 0.07f))
        drawRoundRect(KidColors.PlugAccent, q.p(0.33f, 0.38f), q.sz(0.34f, 0.07f), CornerRadius(q.s * 0.03f))
        // Col et cable
        drawRect(dark, q.p(0.43f, 0.58f), q.sz(0.14f, 0.10f))
        val cable = Path().apply {
            moveTo(q.p(0.5f, 0.66f).x, q.p(0.5f, 0.66f).y)
            cubicTo(
                q.p(0.5f, 0.86f).x, q.p(0.5f, 0.86f).y,
                q.p(0.22f, 0.78f).x, q.p(0.22f, 0.78f).y,
                q.p(0.18f, 0.95f).x, q.p(0.18f, 0.95f).y,
            )
        }
        drawPath(cable, dark, style = Stroke(width = q.s * 0.06f, cap = StrokeCap.Round))
    }
}

/** Camera with a red dot: "the camera is on". Always visible during a call. */
@Composable
fun CameraOnPictogram(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val q = square()
        val body = KidColors.Camera
        drawRoundRect(body, q.p(0.30f, 0.20f), q.sz(0.28f, 0.14f), CornerRadius(q.s * 0.04f))
        drawRoundRect(body, q.p(0.08f, 0.30f), q.sz(0.78f, 0.50f), CornerRadius(q.s * 0.09f))
        drawCircle(KidColors.White, radius = q.s * 0.18f, center = q.p(0.47f, 0.55f))
        drawCircle(body, radius = q.s * 0.12f, center = q.p(0.47f, 0.55f))
        drawCircle(KidColors.White, radius = q.s * 0.035f, center = q.p(0.43f, 0.51f))
        // Point rouge cerne de blanc, visible sur n'importe quelle video.
        drawCircle(KidColors.White, radius = q.s * 0.13f, center = q.p(0.83f, 0.22f))
        drawCircle(KidColors.RecDot, radius = q.s * 0.10f, center = q.p(0.83f, 0.22f))
    }
}

/** Tablet with an orange wrench across its screen: "the tablet is not ready, ask a parent". */
@Composable
fun NotReadyPictogram(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val q = square()
        drawRoundRect(KidColors.Tablet, q.p(0.06f, 0.18f), q.sz(0.88f, 0.64f), CornerRadius(q.s * 0.08f))
        drawRoundRect(KidColors.TabletScreen, q.p(0.12f, 0.24f), q.sz(0.76f, 0.52f), CornerRadius(q.s * 0.03f))
        rotate(-40f) {
            val wrench = KidColors.Wrench
            // Manche, anneau au bout, tete ouverte a droite.
            drawRoundRect(wrench, q.p(0.20f, 0.455f), q.sz(0.48f, 0.09f), CornerRadius(q.s * 0.045f))
            drawCircle(wrench, radius = q.s * 0.07f, center = q.p(0.22f, 0.5f))
            val head = Path().apply { addOval(Rect(q.p(0.71f, 0.5f), q.s * 0.14f)) }
            val jaw = Path().apply { addRect(Rect(q.p(0.75f, 0.455f), q.sz(0.22f, 0.09f))) }
            drawPath(Path().apply { op(head, jaw, PathOperation.Difference) }, wrench)
        }
    }
}

/** Telephone handset. [hangUp] = horizontal handset (red button), otherwise tilted (green button). */
@Composable
fun HandsetPictogram(modifier: Modifier = Modifier, color: Color = KidColors.White, hangUp: Boolean = false) {
    Canvas(modifier) {
        rotate(if (hangUp) 0f else -45f) {
            val q = square()
            val arcTopLeft = q.p(0.18f, 0.36f)
            val arcSize = q.sz(0.64f, 0.64f)
            drawArc(
                color,
                startAngle = 200f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = q.s * 0.15f, cap = StrokeCap.Round),
            )
            // Ecouteur et micro aux deux bouts de l'arc.
            val cx = arcTopLeft.x + arcSize.width / 2f
            val cy = arcTopLeft.y + arcSize.height / 2f
            val r = arcSize.width / 2f
            for (angle in listOf(200.0, 340.0)) {
                val rad = Math.toRadians(angle)
                val px = cx + r * cos(rad).toFloat()
                val py = cy + r * sin(rad).toFloat()
                drawRoundRect(
                    color,
                    topLeft = Offset(px - q.s * 0.13f, py - q.s * 0.02f),
                    size = q.sz(0.26f, 0.17f),
                    cornerRadius = CornerRadius(q.s * 0.07f),
                )
            }
        }
    }
}

/** Arrow pointing left: "go back". */
@Composable
fun BackArrowPictogram(modifier: Modifier = Modifier, color: Color = KidColors.White) {
    Canvas(modifier) {
        val q = square()
        val arrow = Path().apply {
            moveTo(q.p(0.55f, 0.22f).x, q.p(0.55f, 0.22f).y)
            lineTo(q.p(0.27f, 0.5f).x, q.p(0.27f, 0.5f).y)
            lineTo(q.p(0.55f, 0.78f).x, q.p(0.55f, 0.78f).y)
            moveTo(q.p(0.30f, 0.5f).x, q.p(0.30f, 0.5f).y)
            lineTo(q.p(0.78f, 0.5f).x, q.p(0.78f, 0.5f).y)
        }
        drawPath(
            arrow,
            color,
            style = Stroke(width = q.s * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
