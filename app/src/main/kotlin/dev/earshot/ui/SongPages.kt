package dev.earshot.ui

import android.app.SearchManager
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.R
import dev.earshot.data.How
import dev.earshot.data.Play
import dev.earshot.data.Song
import dev.earshot.data.SongStats
import dev.earshot.songGlow
import dev.earshot.music.MusicApp
import dev.earshot.music.MusicApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** What the three dots next to a song open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongSheet(play: Play, service: MusicApp?, removeText: String, onClose: () -> Unit, onOpen: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val song = current(play.song)
    val others = remember { MusicApps.installed(context).filter { it != service } }
    fun close(then: () -> Unit = {}) { scope.launch { state.hide() }.invokeOnCompletion { onClose(); then() } }

    ModalBottomSheet(onClose, sheetState = state, containerColor = look.back, contentColor = look.ink, dragHandle = { BottomSheetDefaults.DragHandle(color = look.accent) }) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface({ close(onOpen) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp), color = look.card) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(song, 60.dp, 14.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                        Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.artist_and_time, song.artist, context.clock(play.at)), color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    }
                    Glyph(R.drawable.ic_next, null, tint = look.inkSoft)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetButton(R.drawable.ic_share, stringResource(R.string.share), Modifier.weight(1f)) { close { MusicApps.share(context, song) } }
                SheetButton(
                    if (song.isFavorite) R.drawable.ic_heart_minus else R.drawable.ic_heart_plus,
                    stringResource(if (song.isFavorite) R.string.remove_favorite else R.string.add_favorite), Modifier.weight(1f),
                ) { context.songGlow.history.setFavorite(song.id, !song.isFavorite) }
                SheetButton(R.drawable.ic_delete, removeText, Modifier.weight(1f)) { close(onRemove) }
            }
            Header(service?.name ?: stringResource(R.string.on_the_web), Modifier.padding(start = 12.dp, top = 10.dp))
            Surface({ close { MusicApps.open(context, song, service?.packageName) } }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp), color = look.card) {
                Row(Modifier.padding(horizontal = 22.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Glyph(R.drawable.ic_open, null, tint = look.inkSoft)
                    Text(stringResource(R.string.go_to_song), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (others.isNotEmpty()) {
                Header(stringResource(R.string.listen_elsewhere), Modifier.padding(start = 12.dp, top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (app in others.take(5)) {
                        Surface({ close { MusicApps.open(context, song, app.packageName) } }, shape = RoundedCornerShape(22.dp), color = look.card) {
                            Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) { AppIcon(app, 34.dp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetButton(icon: Int, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick, modifier, shape = RoundedCornerShape(24.dp), color = look.card) {
        Box(Modifier.height(66.dp), contentAlignment = Alignment.Center) { Glyph(icon, label) }
    }
}

@Composable
fun AppIcon(app: MusicApp, size: Dp) {
    val context = LocalContext.current
    val icon = remember(app.packageName) { MusicApps.icon(context, app.packageName)?.toBitmap(144, 144)?.asImageBitmap() }
    if (icon != null) Image(icon, app.name, Modifier.size(size)) else Glyph(R.drawable.ic_play, app.name)
}

// ---- The page about one song ----

private class SongDetails(val song: Song, val stats: SongStats, val plays: List<Play>, val more: List<Song>)

@Composable
fun SongPage(id: Long, nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val ticks by app.history.changes.collectAsStateWithLifecycle()
    val details by produceState<SongDetails?>(null, id, ticks) {
        value = withContext(Dispatchers.IO) {
            app.history.song(id)?.let { SongDetails(it, app.history.stats(it), app.history.playsOf(id, 40), app.history.songsBy(it.artist, id)) }
        } ?: value // It was just removed from the history: keep showing what we had.
        // A widget may still have shown it long after that.
        if (value == null) nav.close(Page.OneSong(id))
    }
    val d = details ?: return
    val song = d.song
    val colors = coverColors(song)
    val back by animateColorAsState(colors.back, label = "back")
    val service = remember(app.prefs.musicApp) { MusicApps.chosen(context, app.prefs.musicApp) }

    WhiteClock()
    Box(Modifier.fillMaxSize().background(back)) {
        Backdrop(song, colors)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp + navigationBar().calculateBottomPadding())) {
            item {
                Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 86.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Cover(song, 248.dp, 38.dp)
                    Text(
                        song.title, Modifier.padding(top = 26.dp, start = 28.dp, end = 28.dp).semantics { heading() }, color = Color.White,
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                    )
                    Text(song.artist, Modifier.padding(top = 6.dp, start = 28.dp, end = 28.dp), color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    val facts = listOfNotNull(song.album, song.year, song.genre, song.durationMs?.let { "%d:%02d".format(it / 60_000, it / 1000 % 60) })
                    if (facts.isNotEmpty()) Text(
                        facts.joinToString(" • "), Modifier.padding(top = 8.dp, start = 28.dp, end = 28.dp), color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    )
                    Row(Modifier.padding(top = 22.dp, start = 16.dp, end = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface({ MusicApps.open(context, song, service?.packageName) }, Modifier.weight(1f, fill = false), shape = CircleShape, color = colors.accent, contentColor = colors.onAccent) {
                            Row(Modifier.heightIn(min = 54.dp).padding(start = 18.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Glyph(R.drawable.ic_play, null)
                                Text(service?.let { stringResource(R.string.play_in, it.name) } ?: stringResource(R.string.play), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        CornerButton(
                            if (song.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_plus,
                            stringResource(if (song.isFavorite) R.string.remove_favorite else R.string.add_favorite), back = colors.accent.copy(alpha = 0.18f), ink = colors.accent, size = 54.dp,
                        ) { app.history.setFavorite(song.id, !song.isFavorite) }
                        if (song.previewUrl != null) PreviewButton(song.previewUrl, colors)
                    }
                }
            }
            item {
                val s = d.stats
                Card(stringResource(R.string.you_and_song), colors) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Figure("${s.plays}", pluralStringResource(R.plurals.times_heard, s.plays), Modifier.weight(1f))
                        Figure("${s.artistPlays}", stringResource(R.string.times_artist, song.artist), Modifier.weight(1f))
                        Figure("${s.artistSongs}", pluralStringResource(R.plurals.songs_by_artist, s.artistSongs), Modifier.weight(1f))
                    }
                }
            }
            if (d.plays.isNotEmpty()) item {
                Card(stringResource(R.string.when_heard), colors) {
                    for (p in d.plays.take(12)) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Text(context.dayAndClock(p.at), Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(p.how.label), color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (d.more.isNotEmpty()) item {
                Text(
                    stringResource(R.string.more_by, song.artist), Modifier.padding(start = 28.dp, top = 24.dp, bottom = 4.dp).semantics { heading() },
                    color = colors.accent, style = MaterialTheme.typography.titleSmall,
                )
            }
            items(d.more, key = { it.id }) { other ->
                Surface({ nav.open(Page.OneSong(other.id)) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(24.dp), color = Color.Transparent) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(other, 52.dp, 12.dp)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(other.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            other.album?.let { Text(it, color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
            item {
                Surface(
                    { context.openSettings(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, "${song.title} ${song.artist}")) },
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp), shape = RoundedCornerShape(24.dp), color = Color.White.copy(alpha = 0.08f), contentColor = Color.White,
                ) {
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Glyph(R.drawable.ic_search, null, tint = colors.accent)
                        Text(stringResource(R.string.look_up), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 18.dp)) {
            CornerButton(R.drawable.ic_back, stringResource(R.string.back), back = colors.bar, ink = ON_COVER) { nav.back() }
            Spacer(Modifier.weight(1f))
            CornerButton(R.drawable.ic_share, stringResource(R.string.share), back = colors.bar, ink = ON_COVER) { MusicApps.share(context, song) }
        }
    }
}

private val How.label: Int
    get() = when (this) {
        How.ON_DEVICE -> R.string.how_device
        How.CLOUD -> R.string.how_cloud
        How.SEARCH -> R.string.how_search
        How.THIS_PHONE -> R.string.how_phone
        How.LATER -> R.string.how_later
    }

@Composable
private fun Card(title: String, colors: CoverColors, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp).background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(28.dp)).padding(20.dp)) {
        Text(title, Modifier.padding(bottom = 12.dp).semantics { heading() }, color = colors.accent, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun Figure(number: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(number, color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
        Text(label, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
    }
}

/** Plays the 30-second excerpt the catalogue offers, to check it is the right song. */
@Composable
private fun PreviewButton(url: String, colors: CoverColors) {
    var player by remember(url) { mutableStateOf<MediaPlayer?>(null) }
    var ready by remember(url) { mutableStateOf(false) }
    DisposableEffect(url) { onDispose { player?.release() } }
    fun stop() { player?.release(); player = null; ready = false }
    Box(contentAlignment = Alignment.Center) {
        CornerButton(
            if (player == null) R.drawable.ic_headphones else R.drawable.ic_close, stringResource(if (player == null) R.string.play_preview else R.string.stop),
            back = colors.accent.copy(alpha = 0.18f), ink = colors.accent, size = 54.dp,
        ) {
            if (player != null) return@CornerButton stop()
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setOnPreparedListener { ready = true; start() }
                setOnCompletionListener { stop() }
                setOnErrorListener { _, _, _ -> stop(); true }
                try { setDataSource(url); prepareAsync() } catch (_: IOException) { release() }
            }
        }
        if (player != null && !ready) CircularProgressIndicator(Modifier.size(54.dp), color = colors.accent)
    }
}
