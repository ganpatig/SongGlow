package dev.earshot.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size as CoilSize
import dev.earshot.Edition
import dev.earshot.R
import dev.earshot.data.Song
import dev.earshot.songGlow
import dev.earshot.listen.Resting
import dev.earshot.listen.Search
import dev.earshot.music.MusicApps
import dev.earshot.surface.message
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/** The first tab: one big button, and the song it finds. */
@Composable
fun ListenTab(search: Search, song: Song?, colors: CoverColors?, playing: Boolean, onSearch: () -> Unit, onBack: () -> Unit, nav: Nav) {
    // While the finder makes way for a song it stays as it was, so its text does not flip back.
    val finding = remember { arrayOf(search) }
    if (song == null) finding[0] = search
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            song, contentKey = { it?.id },
            transitionSpec = { (fadeIn(tween(420)) + scaleIn(tween(420), 0.96f)) togetherWith fadeOut(tween(260)) }, label = "song",
        ) { shown ->
            if (shown == null) Finder(finding[0], onSearch, nav)
            else NamedSong(current(shown), colors ?: coverColors(shown), playing, onOpen = { nav.open(Page.OneSong(shown.id)) })
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 18.dp)) {
            val back = colors?.bar ?: look.card
            val ink = if (colors != null) ON_COVER else look.inkSoft
            if (song != null) CornerButton(R.drawable.ic_back, stringResource(R.string.back), back = back, ink = ink, onClick = onBack)
            Spacer(Modifier.weight(1f))
            CornerButton(R.drawable.ic_settings, stringResource(R.string.settings), back = back, ink = ink) { nav.open(Page.Settings) }
        }
        if (song != null) WhiteClock()
    }
}

// ---- Looking for a song ----

private val ROUND = RoundedPolygon.circle(numVertices = 10)
private val SCALLOPED = RoundedPolygon.star(numVerticesPerRadius = 10, innerRadius = 0.87f, rounding = CornerRounding(0.32f), innerRounding = CornerRounding(0.32f))
private val MORPH = Morph(ROUND, SCALLOPED)

/** How far down the screen the button sits: a little above the middle. */
private const val BUTTON_AT = 0.43f
private val BUTTON = 238.dp

@Composable
private fun Finder(search: Search, onSearch: () -> Unit, nav: Nav) {
    val app = LocalContext.current.songGlow
    val haptics = LocalHapticFeedback.current
    val listening = search == Search.Listening
    val colors = look
    val spread by animateFloatAsState(if (listening) 1f else 0f, tween(if (listening) 650 else 450, easing = FastOutSlowInEasing), label = "spread")
    val level by app.listener.level.collectAsStateWithLifecycle()
    val loud by animateFloatAsState(if (listening) level else 0f, spring(stiffness = Spring.StiffnessLow), label = "loud")
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val size by animateFloatAsState(
        when { listening -> 1f; pressed -> 0.62f; else -> 0.68f }, spring(0.6f, Spring.StiffnessMediumLow), label = "size",
    )
    val turn = remember { Animatable(0f) }
    LaunchedEffect(listening) { while (listening) turn.animateTo(turn.value + 360f, tween(16_000, easing = LinearEasing)) }
    val path = remember { Path() }

    Box(
        Modifier.fillMaxSize().drawBehind {
            val center = Offset(this.size.width / 2, this.size.height * BUTTON_AT)
            glow(colors.cardHigh, Offset(this.size.width * 0.12f, this.size.height * 0.2f), 0.75f)
            glow(colors.cardHigh, Offset(this.size.width * 0.95f, this.size.height * 0.72f), 0.85f)
            if (spread > 0f) {
                drawCircle(colors.bold, lerp(BUTTON.toPx() * 0.3f, hypot(this.size.width, this.size.height), spread), center)
                drawRect(
                    Brush.verticalGradient(0.84f to Color.Transparent, 1f to colors.onBold.copy(alpha = 0.75f * spread)),
                )
            }
        }
    ) {
        Box(
            Modifier.align(BiasAlignment(0f, BUTTON_AT * 2 - 1)).size(BUTTON)
                .drawBehind {
                    MORPH.into(path, spread)
                    val r = this.size.minDimension / 2 * size * (1 + loud * 0.1f)
                    translate(center.x, center.y) {
                        rotate(turn.value, Offset.Zero) { scale(r, r, Offset.Zero) { drawPath(path, lerp(colors.accent, colors.onBold, spread)) } }
                    }
                }
                .clip(CircleShape)
                .clickable(touch, null, role = Role.Button, onClickLabel = stringResource(R.string.tap_to_see)) {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    if (listening) app.listener.cancelSearch() else onSearch()
                },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                R.drawable.ic_note, stringResource(if (listening) R.string.stop else R.string.tap_to_see),
                Modifier.size(84.dp).scale(0.9f + loud * 0.15f), lerp(colors.onAccent, colors.bold, spread),
            )
        }
        Column(
            Modifier.align(BiasAlignment(0f, 0.38f)).padding(horizontal = 32.dp).widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val why = (search as? Search.Nothing)?.why
            val text = when {
                listening -> R.string.identifying
                why != null -> why.message
                else -> R.string.tap_to_see
            }
            Text(
                stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = lerp(colors.ink, colors.onBold, spread),
                style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            )
            if (why != null) Text(stringResource(if (why == Search.Why.NOT_HERE) R.string.lookup_off else R.string.tap_again), color = colors.inkSoft, style = MaterialTheme.typography.bodyLarge)
            if (!listening) Trouble(nav)
        }
    }
}

/** A nudge when SongGlow cannot listen by itself. Says nothing when all is well. */
@Composable
private fun Trouble(nav: Nav) {
    val app = LocalContext.current.songGlow
    val resting by app.listener.resting.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val held = remember(resting) { app.prefs.heldLately(context.isUnrestricted()) > 0 }
    val stopped by rememberStopped(0)
    val (text, page) = when {
        stopped -> R.string.trouble_stopped to Page.Settings
        // Then it only ever listens when asked to, and that is fine.
        !app.prefs.agreedToListen -> return
        resting == Resting.SWITCHED_OFF -> R.string.trouble_off to Page.Settings
        resting == Resting.NO_PERMISSION || resting == Resting.NOT_SET_UP -> R.string.trouble_setup to Page.Setup
        held -> R.string.trouble_held to Page.Settings
        else -> return
    }
    Surface({ nav.open(page) }, Modifier.padding(top = 14.dp), shape = CircleShape, color = look.card, contentColor = look.accent) {
        Text(stringResource(text), Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** A soft round patch of light. */
private fun DrawScope.glow(color: Color, at: Offset, reach: Float) {
    val radius = size.width * reach
    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.5f), color.copy(alpha = 0f)), at, radius), radius, at)
}

private fun Morph.into(path: Path, progress: Float) {
    path.rewind()
    asCubics(progress).forEachIndexed { i, c ->
        if (i == 0) path.moveTo(c.anchor0X, c.anchor0Y)
        path.cubicTo(c.control0X, c.control0Y, c.control1X, c.control1Y, c.anchor1X, c.anchor1Y)
    }
    path.close()
}

// ---- A song ----

@Composable
private fun NamedSong(song: Song, colors: CoverColors, playing: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    val app = context.songGlow
    val service = remember(app.prefs.musicApp) { MusicApps.chosen(context, app.prefs.musicApp) }
    val haptics = LocalHapticFeedback.current
    Box(Modifier.fillMaxSize().background(colors.back)) {
        Backdrop(song, colors)
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 124.dp, bottom = 130.dp)) {
            Column(
                Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, onClickLabel = stringResource(R.string.song_details), onClick = onOpen).padding(horizontal = 24.dp),
            ) {
                Text(
                    song.title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, color = Color.White, fontSize = 32.sp, lineHeight = 38.sp,
                    fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Text(song.artist, Modifier.padding(top = 6.dp), color = Color.White.copy(alpha = 0.9f), fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.padding(start = 12.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                CornerButton(
                    if (song.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_plus,
                    stringResource(if (song.isFavorite) R.string.remove_favorite else R.string.add_favorite), back = Color.Transparent, ink = colors.accent, size = 48.dp,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    app.history.setFavorite(song.id, !song.isFavorite)
                }
                CornerButton(
                    R.drawable.ic_play, service?.let { stringResource(R.string.play_in, it.name) } ?: stringResource(R.string.play),
                    back = Color.Transparent, ink = colors.accent, size = 48.dp,
                ) { MusicApps.open(context, song, service?.packageName) }
                CornerButton(R.drawable.ic_share, stringResource(R.string.share), back = Color.Transparent, ink = colors.accent, size = 48.dp) { MusicApps.share(context, song) }
            }
            Spacer(Modifier.weight(0.7f))
            Box(Modifier.fillMaxWidth().height(224.dp), contentAlignment = Alignment.Center) {
                SoundBars(colors.accent, playing, Modifier.fillMaxSize())
                Box(
                    Modifier.size(224.dp).clip(RoundedCornerShape(36.dp)).background(Color.Black).clickable(onClickLabel = stringResource(R.string.song_details), onClick = onOpen),
                ) { Cover(song, 224.dp, 0.dp) }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

/** The cover, blown up and blurred, with the edges darkened so text stays readable. */
@Composable
fun Backdrop(song: Song, colors: CoverColors) {
    val context = LocalContext.current
    val cover = Edition.cover(song)
    Box(Modifier.fillMaxSize()) {
        if (cover != null) AsyncImage(
            remember(cover) { ImageRequest.Builder(context).data(cover).size(CoilSize(160, 160)).build() }, null,
            Modifier.fillMaxSize().blur(28.dp), contentScale = ContentScale.Crop, alpha = 0.55f,
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to colors.back.copy(alpha = 0.92f), 0.25f to colors.back.copy(alpha = 0.5f), 0.7f to colors.back.copy(alpha = 0.55f), 1f to colors.back)
            )
        )
    }
}

/** Sound waves running behind the cover. They move only while the song is still playing. */
@Composable
private fun SoundBars(color: Color, moving: Boolean, modifier: Modifier = Modifier) {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        // Thirty steps a second is plenty for this, and half the work of drawing every frame.
        while (moving) { delay(33); time.floatValue += 0.033f }
    }
    Canvas(modifier) {
        val wide = 14.dp.toPx()
        val step = wide + 2.dp.toPx()
        val count = (size.width / step).toInt() + 2
        val start = (size.width - count * step) / 2
        val t = time.floatValue
        for (i in 0 until count) {
            val wave = 0.5f * sin(i * 1.7f + t * 2.6f) + 0.3f * sin(i * 0.63f - t * 3.7f) + 0.2f * sin(i * 3.1f + t * 5.3f)
            val tall = size.height * (0.3f + 0.36f * abs(wave))
            drawRoundRect(
                color.copy(alpha = if (i % 3 == 1) 0.85f else 0.6f), Offset(start + i * step, (size.height - tall) / 2), Size(wide, tall), CornerRadius(wide / 2),
            )
        }
    }
}
