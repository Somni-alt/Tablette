package fr.tablette.appels.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Colours of the child screens: few, saturated, always paired with a shape and a voice. */
object KidColors {
    val Background = Color(0xFFFFF6E5)
    val Tile = Color(0xFFFFFFFF)
    val TileAsleep = Color(0xFFE6E3EE)
    val Word = Color(0xFF1F2A44)
    val WordAsleep = Color(0xFF6B6880)
    val Highlight = Color(0xFFFFD25A)

    val Green = Color(0xFF2E9E44)
    val Red = Color(0xFFD7263D)
    val BackGrey = Color(0xFFB8B8B8)
    val Grey = Color(0xFF9E9E9E)
    val White = Color(0xFFFFFFFF)

    val Moon = Color(0xFFF2C94C)
    val NightSky = Color(0xFF3B3F72)
    val Cloud = Color(0xFF9AA5B1)
    val Cross = Color(0xFFD7263D)
    val Plug = Color(0xFF4A4A4A)
    val PlugAccent = Color(0xFFF2A33A)
    val Camera = Color(0xFF263238)
    val RecDot = Color(0xFFE53935)
    val Tablet = Color(0xFF37474F)
    val TabletScreen = Color(0xFFCFD8DC)
    val Wrench = Color(0xFFF2A33A)

    /** Background colours for a contact without photo (picked from the contact id). */
    val LetterPalette = listOf(
        Color(0xFF3D7DD8), Color(0xFFE76F51), Color(0xFF2A9D8F),
        Color(0xFF9B5DE5), Color(0xFFF4A261), Color(0xFFD94F8A),
    )
}

/**
 * Font of the big words. TODO: bundle Andika (res/font/andika_regular.ttf, OFL licence),
 * designed for beginning readers (architecture 4.1), and use FontFamily(Font(R.font.andika_regular)).
 */
val WordFont: FontFamily = FontFamily.SansSerif

/**
 * Minimum size of the child's main buttons: 40 mm or more on an 8.7-inch tablet, depending on the
 * display density setting. Big buttons usually take 80 % of their area, which is much larger.
 */
val MinChildTarget = 240.dp

private val AdminColors = lightColorScheme(
    primary = Color(0xFF2F5D8A),
    secondary = Color(0xFF4F6D7A),
    background = Color(0xFFF7F7F7),
    surface = Color(0xFFFFFFFF),
    error = Color(0xFFB3261E),
)

@Composable
fun TabletteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AdminColors, content = content)
}
