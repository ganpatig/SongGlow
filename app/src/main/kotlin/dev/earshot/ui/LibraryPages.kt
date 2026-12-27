package dev.earshot.ui

import android.content.Context
import android.net.ConnectivityManager
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.R
import dev.earshot.data.Getting
import dev.earshot.data.Library
import dev.earshot.data.LibraryUpdate
import dev.earshot.data.Song
import dev.earshot.data.songKey
import dev.earshot.songGlow
import dev.earshot.music.MusicApps
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryPage(nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val packs = app.library.packs
    val ticks by app.prefs.changes.collectAsStateWithLifecycle()
    val known by app.library.size.collectAsStateWithLifecycle()
    val here by packs.here.collectAsStateWithLifecycle()
    val offers by packs.offers.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    var reached by remember { mutableStateOf(true) }
    var tries by remember { mutableIntStateOf(0) }
    val get = rememberGetter()
    LaunchedEffect(tries) { reached = withContext(Dispatchers.IO) { packs.isFresh() } }

    PageColumn(stringResource(R.string.library), nav::back) {
        Text("%,d".format(known), Modifier.padding(horizontal = 28.dp), color = look.accent, style = MaterialTheme.typography.displayMedium)
        Paragraph(pluralStringResource(R.plurals.library_about, known), Modifier.padding(bottom = 12.dp))
        Group(null,
            { SwitchRow(it, stringResource(R.string.library_update), stringResource(R.string.library_update_text), app.prefs.library) { on -> app.prefs.library = on; LibraryUpdate.arrange(context) } },
            { SettingRow(it, stringResource(R.string.region), regionName(app.country()) + if (app.prefs.region.isEmpty()) " " + stringResource(R.string.automatic) else "", onClick = { choosing = true }) },
            { SettingRow(it, stringResource(R.string.library_all), onClick = { nav.open(Page.Songs) }) { Glyph(R.drawable.ic_next, null, tint = look.inkSoft) } },
            // Only songs that were looked up are learned.
            *(if (app.facts == null) emptyArray() else arrayOf<@Composable (Shape) -> Unit>({
                SettingRow(it, stringResource(R.string.library_forget), stringResource(R.string.library_forget_text), onClick = { app.forgetHeard() })
            })),
        )

        // What is on the phone comes first, then everything else by name.
        val wanted = remember(ticks) { app.prefs.packs }
        val regions = (offers.map { it.region } + here.keys + wanted).distinct().filter { it.length == 2 }.sortedWith(compareBy({ it !in wanted && it !in here }, ::regionName))
        Group(stringResource(R.string.library_regions),
            { SettingRow(it, stringResource(R.string.library_world), stringResource(R.string.library_world_text, songsCounted(packs.worldSongs))) { Glyph(R.drawable.ic_check, stringResource(R.string.pack_here), tint = look.accent) } },
            *regions.map { region ->
                @Composable { shape: Shape ->
                    RegionRow(shape, region, onGet = { get(region) }, onRemove = { removing = region })
                }
            }.toTypedArray(),
            *(if (offers.isEmpty() && !reached) arrayOf<@Composable (Shape) -> Unit>({
                SettingRow(it, stringResource(R.string.library_unreached), stringResource(R.string.library_unreached_text), onClick = { tries++ })
            }) else emptyArray()),
        )
        Paragraph(stringResource(R.string.library_how), Modifier.padding(top = 20.dp))
        val checked = remember(ticks) { app.prefs.libraryUpdatedAt }
        if (checked > 0) Paragraph(stringResource(R.string.library_checked, context.dayAndClock(checked)), Modifier.padding(top = 10.dp))
        Paragraph(stringResource(R.string.library_credit), Modifier.padding(top = 10.dp))
    }

    removing?.let { region -> PackDialog(region, onTry = { get(region) }) { removing = null } }
    if (choosing) RegionDialog(app.prefs.region, { choosing = false }) { code ->
        choosing = false
        app.prefs.region = code
        app.library.settleIn(app.country())
        LibraryUpdate.arrange(context)
    }
}

/** Takes the songs of a region off the phone, or stops fetching them. Where that is stuck, it can also go on right away. */
@Composable
private fun PackDialog(region: String, onTry: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val packs = context.songGlow.library.packs
    // As they were when it opened, so that no button changes under a finger.
    val state = remember { packs.getting.value[region] }
    val here = remember { region in packs.here.value }
    val stuck = state != null && state !is Getting.Loading
    val remove = @Composable {
        TextButton({ onClose(); LibraryUpdate.drop(context, region) }) { Text(stringResource(if (here) R.string.pack_remove else R.string.pack_stop), color = look.warn) }
    }
    AlertDialog(
        onDismissRequest = onClose, containerColor = look.card,
        title = { Text(if (stuck) regionName(region) else stringResource(if (here) R.string.pack_remove_ask else R.string.pack_stop_ask, regionName(region))) },
        text = { Text(gettingText(state.takeIf { stuck }) ?: stringResource(if (here) R.string.pack_remove_text else R.string.pack_stop_text)) },
        confirmButton = { if (stuck) TextButton({ onClose(); onTry() }) { Text(stringResource(R.string.pack_try_now)) } else remove() },
        dismissButton = { if (stuck) remove() else TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RegionRow(shape: Shape, region: String, onGet: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val packs = context.songGlow.library.packs
    val getting by packs.getting.collectAsStateWithLifecycle()
    val here by packs.here.collectAsStateWithLifecycle()
    val offers by packs.offers.collectAsStateWithLifecycle()
    val state = getting[region]
    val mine = here[region]
    val offer = offers.firstOrNull { it.region == region }
    val newer = mine != null && offer != null && offer.file != mine.file.name
    val text = gettingText(state) ?: when {
        newer -> stringResource(R.string.pack_newer)
        mine != null -> stringResource(R.string.pack_size, songsCounted(mine.pack.songs), Formatter.formatShortFileSize(context, mine.pack.data.capacity().toLong()))
        offer != null -> stringResource(R.string.pack_size, songsCounted(offer.songs), Formatter.formatShortFileSize(context, offer.size))
        else -> null
    }
    SettingRow(shape, regionName(region), text, onClick = if (state != null || mine != null && !newer) onRemove else onGet) {
        when {
            state is Getting.Loading -> CircularProgressIndicator({ state.bytes.toFloat() / state.of }, Modifier.size(24.dp), look.accent, 3.dp, look.cardHigh)
            state != null -> Glyph(R.drawable.ic_clock, null, tint = look.inkSoft)
            mine != null && !newer -> Glyph(R.drawable.ic_check, stringResource(R.string.pack_here), tint = look.accent)
            else -> Glyph(R.drawable.ic_download, stringResource(R.string.pack_get), tint = look.accent)
        }
    }
}

/** One line on how a download is going, or null when there is none. */
@Composable
fun gettingText(state: Getting?): String? {
    val context = LocalContext.current
    return when (state) {
        null -> null
        Getting.Waiting -> stringResource(R.string.pack_waiting)
        is Getting.Loading -> stringResource(R.string.pack_loading, Formatter.formatShortFileSize(context, state.bytes), Formatter.formatShortFileSize(context, state.of))
        Getting.Interrupted -> stringResource(R.string.pack_interrupted)
        Getting.NoSpace -> stringResource(R.string.pack_no_space)
    }
}

@Composable
private fun songsCounted(n: Int) = pluralStringResource(R.plurals.songs_counted, n, "%,d".format(n))

/** Starts fetching a region's songs. Asks first where that could cost something. */
@Composable
fun rememberGetter(): (String) -> Unit {
    val context = LocalContext.current
    val app = context.songGlow
    val snack = LocalSnack.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<String?>(null) }
    val full = stringResource(R.string.library_most, Library.MOST_REGIONS)
    asking?.let { region ->
        val size = Formatter.formatShortFileSize(context, app.library.packs.offer(region)?.size ?: 0)
        AlertDialog(
            onDismissRequest = { asking = null }, containerColor = look.card,
            title = { Text(stringResource(R.string.pack_mobile_ask)) }, text = { Text(stringResource(R.string.pack_mobile_text, regionName(region), size)) },
            confirmButton = { TextButton({ asking = null; LibraryUpdate.get(context, region, anyNetwork = true) }) { Text(stringResource(R.string.pack_mobile_now)) } },
            dismissButton = { TextButton({ asking = null; LibraryUpdate.get(context, region, anyNetwork = false) }) { Text(stringResource(R.string.pack_mobile_later)) } },
        )
    }
    return { region ->
        when {
            region !in app.prefs.packs && app.prefs.packs.size >= Library.MOST_REGIONS -> scope.launch { snack.showSnackbar(full) }
            context.isMetered() -> asking = region
            // Nobody was asked about mobile data, so it is not used later on either.
            else -> LibraryUpdate.get(context, region, anyNetwork = false)
        }
    }
}

@Composable
private fun RegionDialog(chosen: String, onClose: () -> Unit, onPick: (String) -> Unit) {
    val list = remember { Locale.getISOCountries().filter { regionName(it) != it }.sortedBy(::regionName) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = look.card,
        title = { Text(stringResource(R.string.region)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                for (code in listOf("") + list) Row(
                    Modifier.fillMaxWidth().selectable(code == chosen, role = Role.RadioButton) { onPick(code) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (code.isEmpty()) stringResource(R.string.follow_phone) else regionName(code), Modifier.weight(1f), color = look.ink, style = MaterialTheme.typography.bodyLarge)
                    RadioButton(code == chosen, null)
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

fun regionName(code: String): String = Locale("", code).displayCountry

/** Whether going online now would cost data. */
fun Context.isMetered() = getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

/** Everything the song packs know, best known first, to look through or search. */
@Composable
fun SongsPage(nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val packs = app.library.packs
    val here by packs.here.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val found by produceState<LongArray?>(null, text, here) {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isNotEmpty()) delay(150)
        value = withContext(Dispatchers.Default) { packs.find(words) { ensureActive() } }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        TopRow(stringResource(R.string.library_all_title), onBack = nav::back)
        Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 10.dp)) { SearchField(text, stringResource(R.string.library_search), { text = it }) }
        val list = found ?: return@Column
        if (list.isEmpty()) return@Column Paragraph(stringResource(R.string.no_results), Modifier.padding(top = 24.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp + navigationBar().calculateBottomPadding())) {
            items(list.size, key = { list[it] }) { i ->
                val song = remember(list[i]) { packs.song(list[i]) } ?: return@items
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                        .clickable { MusicApps.open(context, Song(key = songKey(song.title, song.artist), title = song.title, artist = song.artist), MusicApps.chosen(context, app.prefs.musicApp)?.packageName) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(look.cardHigh), contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_note, null, Modifier.size(20.dp), look.inkSoft) }
                    Column(Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, color = look.inkSoft, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
