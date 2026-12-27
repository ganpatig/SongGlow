package dev.earshot.ui

import android.R.color as system
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import dev.earshot.Edition
import dev.earshot.data.Song
import dev.earshot.surface.Surfaces
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The app's colours: the phone's own wallpaper palette, laid on thick. */
@Immutable
data class Look(
    val back: Color,
    /** Rows, cards and the toolbar. */
    val card: Color,
    /** Things that sit on a card. */
    val cardHigh: Color,
    val ink: Color,
    val inkSoft: Color,
    val accent: Color,
    val onAccent: Color,
    /** The vivid one, for the main switch and while a song is being identified. */
    val bold: Color,
    val onBold: Color,
    val warn: Color,
)

private val LocalLook = staticCompositionLocalOf<Look> { error("Wrap this in SongGlowTheme") }

val look: Look
    @Composable @ReadOnlyComposable get() = LocalLook.current

@Composable
fun SongGlowTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    // The palette follows the wallpaper, and a new one arrives as a configuration change.
    val configuration = LocalConfiguration.current
    val look = remember(dark, configuration) { if (dark) darkLook(context) else lightLook(context) }
    CompositionLocalProvider(LocalLook provides look) {
        MaterialTheme(colorScheme = remember(look, dark) { look.scheme(dark) }, content = content)
    }
}

private fun Context.tone(id: Int) = Color(getColor(id))

private fun darkLook(c: Context): Look {
    val deep = c.tone(system.system_accent1_900)
    val mid = c.tone(system.system_accent1_800)
    return Look(
        back = lerp(Color.Black, deep, 0.72f),
        card = lerp(deep, mid, 0.42f),
        cardHigh = lerp(mid, c.tone(system.system_accent1_700), 0.35f),
        ink = c.tone(system.system_accent1_50),
        inkSoft = c.tone(system.system_accent2_300),
        accent = c.tone(system.system_accent1_200),
        onAccent = deep,
        bold = vivid(c.tone(system.system_accent1_300)),
        onBold = lerp(deep, mid, 0.5f),
        warn = Color(0xFFFFB4AB),
    )
}

private fun lightLook(c: Context) = Look(
    back = c.tone(system.system_accent1_10),
    card = lerp(c.tone(system.system_accent1_50), c.tone(system.system_accent1_100), 0.35f),
    cardHigh = c.tone(system.system_accent1_100),
    ink = c.tone(system.system_accent1_900),
    inkSoft = c.tone(system.system_accent2_600),
    accent = c.tone(system.system_accent1_600),
    onAccent = Color.White,
    bold = vivid(c.tone(system.system_accent1_300)),
    onBold = c.tone(system.system_accent1_900),
    warn = Color(0xFFBA1A1A),
)

/** A brighter version of the same hue. Greys stay grey. */
private fun vivid(color: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    if (hsv[1] < 0.12f) return color
    hsv[1] = 1f
    hsv[2] = 1f
    return lerp(color, Color(android.graphics.Color.HSVToColor(hsv)), 0.6f)
}

private fun Look.scheme(dark: Boolean) = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent, onPrimary = onAccent, primaryContainer = cardHigh, onPrimaryContainer = ink,
    secondary = accent, onSecondary = onAccent, secondaryContainer = cardHigh, onSecondaryContainer = ink,
    tertiary = accent, onTertiary = onAccent, tertiaryContainer = cardHigh, onTertiaryContainer = ink,
    background = back, onBackground = ink, surface = back, onSurface = ink,
    surfaceVariant = cardHigh, onSurfaceVariant = inkSoft, surfaceTint = accent,
    surfaceBright = cardHigh, surfaceDim = back,
    surfaceContainerLowest = back, surfaceContainerLow = card, surfaceContainer = card,
    surfaceContainerHigh = card, surfaceContainerHighest = cardHigh,
    outline = inkSoft, outlineVariant = cardHigh, error = warn,
)

/** Colours taken from a cover: a soft accent on a deep background of the same hue. */
@Immutable
data class CoverColors(val accent: Color, val onAccent: Color, val back: Color, val bar: Color) {
    companion object {
        fun of(cover: Bitmap): CoverColors {
            val small = Bitmap.createScaledBitmap(cover, SIDE, SIDE, true)
            val pixels = IntArray(SIDE * SIDE).also { small.getPixels(it, 0, SIDE, 0, 0, SIDE, SIDE) }
            // Add every pixel up as an arrow pointing at its hue, as long as it is colourful.
            val x = FloatArray(BINS)
            val y = FloatArray(BINS)
            val weight = FloatArray(BINS)
            val hsv = FloatArray(3)
            for (p in pixels) {
                android.graphics.Color.colorToHSV(p, hsv)
                val w = hsv[1] * hsv[1] * hsv[2]
                val bin = (hsv[0] / 360f * BINS).toInt().coerceAtMost(BINS - 1)
                val angle = hsv[0] * PI.toFloat() / 180f
                x[bin] += w * cos(angle); y[bin] += w * sin(angle); weight[bin] += w
            }
            val best = (0 until BINS).maxBy { weight[it] + 0.6f * (weight[(it + 1) % BINS] + weight[(it + BINS - 1) % BINS]) }
            val hue = (atan2(y[best], x[best]) * 180f / PI.toFloat() + 360f) % 360f
            val strength = (weight.sum() / pixels.size * 4f).coerceIn(0f, 1f)
            return of(hue, if (strength < 0.06f) 0f else strength)
        }

        private fun of(hue: Float, strength: Float) = CoverColors(
            accent = hsl(hue, 0.25f * minOf(1f, strength * 8) + 0.6f * strength, 0.79f),
            onAccent = hsl(hue, 0.5f * strength, 0.13f),
            back = hsl(hue, 0.12f * minOf(1f, strength * 8) + 0.3f * strength, 0.13f),
            bar = hsl(hue, 0.12f * minOf(1f, strength * 8) + 0.3f * strength, 0.09f),
        )

        private fun hsl(h: Float, s: Float, l: Float) = Color(ColorUtils.HSLToColor(floatArrayOf(h, s.coerceIn(0f, 1f), l)))

        private const val SIDE = 32
        private const val BINS = 24
    }
}

/** Icons on a cover's dark background, whatever the theme. */
val ON_COVER = Color.White.copy(alpha = 0.8f)

/** White status bar icons for as long as this is on screen: cover pages are dark in the light theme too. */
@Composable
fun WhiteClock() {
    val window = LocalActivity.current?.window ?: return
    val dark = isSystemInDarkTheme()
    DisposableEffect(window, dark) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        fun count(change: Int) {
            covers += change
            bars.isAppearanceLightStatusBars = covers == 0 && !dark
            bars.isAppearanceLightNavigationBars = covers == 0 && !dark
        }
        count(1)
        onDispose { count(-1) }
    }
}

/** Cover pages on screen. There are two for a moment while one slides over the other. */
private var covers = 0

/** The colours of [song]'s cover, or the app's own until it has loaded. */
@Composable
fun coverColors(song: Song): CoverColors {
    val context = LocalContext.current
    val own = look
    val plain = remember(own) { CoverColors(own.accent, own.onAccent, if (own.back.luminance() < 0.2f) own.back else own.onBold, own.card) }
    val colors by produceState(plain, Edition.cover(song), plain) {
        value = plain
        val cover = Surfaces.artwork(context, song, 128) ?: return@produceState
        value = withContext(Dispatchers.Default) { CoverColors.of(cover) }
    }
    return colors
}
