package fr.tablette.appels.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.tablette.appels.core.Contact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val TAG = "Tablette/ChildUi"
private const val PHOTO_MAX_PX = 768
private const val LOW_BATTERY_PERCENT = 15

private val GreyFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/**
 * Round contact photo. Without photo: a big coloured circle with the first letter.
 * [greyed] desaturates it (quiet hours). [badge] is drawn in the top-right corner (moon...).
 */
@Composable
fun ContactPhoto(
    contact: Contact,
    modifier: Modifier = Modifier,
    greyed: Boolean = false,
    badge: (@Composable () -> Unit)? = null,
) {
    val path = contact.photoPath
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path) {
        value = if (path == null) null else withContext(Dispatchers.IO) { decodePhoto(path) }
    }
    Box(modifier.aspectRatio(1f)) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(if (greyed) KidColors.Grey else letterColor(contact)),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = contact.displayName,
                    contentScale = ContentScale.Crop,
                    colorFilter = if (greyed) GreyFilter else null,
                    alpha = if (greyed) 0.6f else 1f,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                InitialLetter(initialOf(contact))
            }
        }
        if (badge != null) {
            Box(Modifier.align(Alignment.TopEnd).fillMaxSize(0.38f)) { badge() }
        }
    }
}

/** Neutral grey circle, used when the contact is unknown (end screen). */
@Composable
fun UnknownPhoto(modifier: Modifier = Modifier) {
    Box(modifier.aspectRatio(1f).clip(CircleShape).background(KidColors.Grey))
}

@Composable
private fun InitialLetter(letter: String) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val fontSize = with(LocalDensity.current) { (minOf(maxWidth, maxHeight) * 0.5f).toSp() }
        Text(
            text = letter,
            color = KidColors.White,
            fontSize = fontSize,
            fontWeight = FontWeight.Bold,
            fontFamily = WordFont,
        )
    }
}

private fun initialOf(contact: Contact): String {
    val source = contact.label.ifBlank { contact.displayName }.trim()
    return source.firstOrNull()?.toString()?.uppercase(Locale.FRANCE) ?: "?"
}

private fun letterColor(contact: Contact): Color =
    KidColors.LetterPalette[Math.floorMod(contact.id.hashCode(), KidColors.LetterPalette.size)]

private fun decodePhoto(path: String): ImageBitmap? = try {
    val file = File(path)
    if (!file.isFile) {
        null
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PHOTO_MAX_PX && bounds.outHeight / (sample * 2) >= PHOTO_MAX_PX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
    }
} catch (e: Exception) {
    Log.w(TAG, "Cannot decode contact photo", e)
    null
}

/**
 * Big word that shrinks to fit its box. [highlighted] lights it up while the voice speaks,
 * to link the sound and the written word.
 */
@Composable
fun BigWord(
    word: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    color: Color = KidColors.Word,
    maxFontSize: TextUnit = 140.sp,
) {
    val background by animateColorAsState(
        targetValue = if (highlighted) KidColors.Highlight else Color.Transparent,
        animationSpec = tween(durationMillis = 250),
        label = "word-highlight",
    )
    Box(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = word,
            style = TextStyle(
                color = color,
                fontFamily = WordFont,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = maxFontSize, stepSize = 2.sp),
        )
    }
}

/**
 * Big round button filling [fraction] of the smallest side of its area,
 * and at least [MinChildTarget] when the area allows it.
 */
@Composable
fun BigRoundButton(
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fraction: Float = 0.8f,
    content: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val available = minOf(maxWidth, maxHeight)
        val side: Dp = maxOf(available * fraction, minOf(MinChildTarget, available))
        Box(
            Modifier
                .size(side)
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .background(if (enabled) color else color.copy(alpha = 0.5f))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/** Plug pictogram shown on the home screen when the battery is low; tap = voice again. */
@Composable
fun LowBatteryBadge(onTap: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(120.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(KidColors.White)
            .clickable(onClick = onTap)
            .padding(12.dp),
    ) {
        PlugPictogram(Modifier.fillMaxSize())
    }
}

/** True while the battery is at or below 15 % and the tablet is not plugged in. */
@Composable
fun rememberBatteryLow(): Boolean {
    val context = LocalContext.current
    var low by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent != null) low = isBatteryLow(intent)
            }
        }
        val sticky = try {
            context.registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                Context.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Cannot watch the battery", e)
            null
        }
        if (sticky != null) low = isBatteryLow(sticky)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }
    return low
}

private fun isBatteryLow(intent: Intent): Boolean {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    if (level < 0 || scale <= 0) return false
    return plugged == 0 && level * 100 / scale <= LOW_BATTERY_PERCENT
}

/**
 * True while Android has a default network with internet access (Wi-Fi or mobile data).
 * Starts optimistic (true) and stays true if the network state cannot be read.
 */
@Composable
fun rememberNetworkAvailable(): Boolean {
    val context = LocalContext.current
    var available by remember { mutableStateOf(true) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var current: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                current = network
                available = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            override fun onLost(network: Network) {
                if (current == null || network == current) available = false
            }
        }
        val registered = try {
            if (cm != null) {
                available = cm.getNetworkCapabilities(cm.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                // Rappels sur le fil principal : l'etat Compose est modifie la ou il est lu.
                cm.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot watch the network", e)
            available = true
            false
        }
        onDispose {
            if (registered) {
                try {
                    cm?.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                }
            }
        }
    }
    return available
}

/** Lets a voice play at most once per [intervalMs]. */
class VoiceThrottle(private val intervalMs: Long) {
    private var lastMs = 0L

    fun ready(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastMs != 0L && nowMs - lastMs < intervalMs) return false
        lastMs = nowMs
        return true
    }
}
