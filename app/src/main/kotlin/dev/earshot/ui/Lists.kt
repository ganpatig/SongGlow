package dev.earshot.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.R
import dev.earshot.data.DayPart
import dev.earshot.data.History
import dev.earshot.data.HistoryFilter
import dev.earshot.data.Play
import dev.earshot.songGlow
import dev.earshot.music.MusicApp
import dev.earshot.music.MusicApps
import dev.earshot.surface.SongTile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- History ----

/** Stretches of days to narrow the history to. A picked date is stored as its epoch day. */
private enum class Days(val label: Int, val back: Long, val length: Long) {
    TODAY(R.string.today, 0, 1), YESTERDAY(R.string.yesterday, 1, 1), WEEK(R.string.last_7_days, 6, 7), MONTH(R.string.last_30_days, 29, 30),
}

private val DayPart.label: Int
    get() = when (this) {
        DayPart.MORNING -> R.string.morning
        DayPart.AFTERNOON -> R.string.afternoon
        DayPart.EVENING -> R.string.evening
        DayPart.NIGHT -> R.string.night
    }

@Composable
fun HistoryTab(nav: Nav) {
    val app = LocalContext.current.songGlow
    val ticks by app.history.changes.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    var days by rememberSaveable { mutableStateOf<Days?>(null) }
    var date by rememberSaveable { mutableStateOf<Long?>(null) }
    var part by rememberSaveable { mutableStateOf<DayPart?>(null) }
    var searching by remember { mutableStateOf(false) }
    var limit by rememberSaveable { mutableIntStateOf(PAGE) }

    val filter = remember(text, days, date, part, LocalDate.now()) {
        val first = date?.let(LocalDate::ofEpochDay) ?: days?.let { LocalDate.now().minusDays(it.back) }
        val length = if (date != null) 1 else days?.length ?: 1
        HistoryFilter(text, first?.startMillis(), first?.plusDays(length)?.startMillis(), part)
    }
    val plays by produceState<List<Play>?>(null, ticks, filter, limit) { value = withContext(Dispatchers.IO) { app.history.plays(filter, limit) } }

    // Everything on this page counts as seen.
    LaunchedEffect(ticks) { app.prefs.historySeenAt = System.currentTimeMillis() }
    DisposableEffect(Unit) { onDispose { app.prefs.historySeenAt = System.currentTimeMillis() } }

    val list = rememberLazyListState()
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last -> if (last > limit - 30) limit += PAGE }
    }
    LaunchedEffect(filter) { if (filter.isActive) list.scrollToItem(0) }
    BackHandler(filter.isActive) { text = ""; days = null; date = null; part = null }

    SongList(
        nav, plays, stringResource(R.string.history), list,
        empty = when {
            filter.isActive -> stringResource(R.string.no_results)
            else -> stringResource(R.string.no_history)
        },
        above = {
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SearchField(text, stringResource(R.string.search_history), { text = it }, { searching = it })
                AnimatedVisibility(searching || filter.isActive) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DayFilter(days, date) { d, picked -> days = d; date = picked }
                        TimeFilter(part) { part = it }
                    }
                }
            }
        },
    )
}

private const val PAGE = 150

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchField(text: String, hint: String, onText: (String) -> Unit, onFocus: (Boolean) -> Unit = {}) {
    val focus = LocalFocusManager.current
    // Putting the keyboard away ends the search, so the field should not keep blinking.
    val typing = WindowInsets.isImeVisible
    var typed by remember { mutableStateOf(false) }
    LaunchedEffect(typing) { if (typed && !typing) focus.clearFocus(); typed = typing }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(CircleShape).background(look.card).padding(start = 20.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Glyph(R.drawable.ic_search, null, tint = look.inkSoft)
        BasicTextField(
            text, onText, Modifier.weight(1f).onFocusChanged { onFocus(it.isFocused) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = look.ink), singleLine = true, cursorBrush = SolidColor(look.accent),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text(hint, color = look.inkSoft, style = MaterialTheme.typography.bodyLarge)
                    field()
                }
            },
        )
        if (text.isNotEmpty()) CornerButton(R.drawable.ic_close, stringResource(R.string.clear_search), back = Color.Transparent) { onText(""); focus.clearFocus() }
    }
}

@Composable
private fun FilterPill(icon: Int, text: String, on: Boolean, onClick: () -> Unit) {
    Surface(onClick, shape = CircleShape, color = if (on) look.accent else look.card, contentColor = if (on) look.onAccent else look.inkSoft) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(icon, null, Modifier.size(18.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayFilter(days: Days?, date: Long?, onPick: (Days?, Long?) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var calendar by remember { mutableStateOf(false) }
    Box {
        val label = date?.let { context.dayName(LocalDate.ofEpochDay(it)) } ?: stringResource(days?.label ?: R.string.any_day)
        FilterPill(R.drawable.ic_calendar, label, days != null || date != null) { open = true }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp), containerColor = look.card) {
            DropdownMenuItem({ Text(stringResource(R.string.any_day)) }, { open = false; onPick(null, null) })
            for (d in Days.entries) DropdownMenuItem({ Text(stringResource(d.label)) }, { open = false; onPick(d, null) })
            DropdownMenuItem({ Text(stringResource(R.string.pick_date)) }, { open = false; calendar = true })
        }
    }
    if (calendar) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (date ?: LocalDate.now().toEpochDay()) * DAY,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= LocalDate.now().toEpochDay() * DAY
                override fun isSelectableYear(year: Int) = year <= LocalDate.now().year
            },
        )
        DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = {
                TextButton({
                    calendar = false
                    state.selectedDateMillis?.let { onPick(null, Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()) }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ calendar = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state, showModeToggle = false) }
    }
}

private const val DAY = 24 * 3600_000L

@Composable
private fun TimeFilter(part: DayPart?, onPick: (DayPart?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterPill(R.drawable.ic_clock, stringResource(part?.label ?: R.string.any_time), part != null) { open = true }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp), containerColor = look.card) {
            DropdownMenuItem({ Text(stringResource(R.string.any_time)) }, { open = false; onPick(null) })
            for (p in DayPart.entries) DropdownMenuItem({ Text(stringResource(p.label)) }, { open = false; onPick(p) })
        }
    }
}

/** Asks Android to add the Quick Settings tile. */
fun addTile(context: Context) {
    context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, SongTile::class.java), context.getString(R.string.app_name), Icon.createWithResource(context, R.drawable.ic_note), context.mainExecutor,
    ) { }
}

// ---- Favourites ----

@Composable
fun FavoritesTab(nav: Nav) {
    val app = LocalContext.current.songGlow
    val ticks by app.history.changes.collectAsStateWithLifecycle()
    val songs by produceState<List<Play>?>(null, ticks) { value = withContext(Dispatchers.IO) { app.history.favorites().sortedByDescending { it.at } } }
    SongList(nav, songs, stringResource(R.string.favorites), rememberLazyListState(), stringResource(R.string.no_favorites), favorites = true)
}

// ---- The list both tabs share ----

@Composable
private fun SongList(
    nav: Nav, plays: List<Play>?, title: String, list: androidx.compose.foundation.lazy.LazyListState, empty: String,
    favorites: Boolean = false, above: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.songGlow
    val swiped = remember { mutableStateOf<Long?>(null) }
    var sheet by remember { mutableStateOf<Play?>(null) }
    val service = remember(app.prefs.musicApp) { MusicApps.chosen(context, app.prefs.musicApp) }
    val days = remember(plays) { plays.orEmpty().groupBy { dayOf(it.at) } }
    val remove = rememberRemover()

    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val back = look.back
    LazyColumn(Modifier.fillMaxSize().drawWithContent {
        drawContent()
        // Keeps the clock readable while songs scroll past beneath it.
        val end = (top + 14.dp).toPx()
        drawRect(Brush.verticalGradient(0f to back, 0.55f to back.copy(alpha = 0.85f), 1f to back.copy(alpha = 0f), endY = end), size = Size(size.width, end))
    }, list, contentPadding = PaddingValues(bottom = 120.dp + navigationBar().calculateBottomPadding())) {
        item("title") { TopRow(title) { CornerButton(R.drawable.ic_settings, stringResource(R.string.settings)) { nav.open(Page.Settings) } } }
        item("above") { above() }
        if (plays != null && plays.isEmpty()) item("empty") {
            Column(Modifier.fillParentMaxHeight(0.55f).fillMaxWidth().padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Glyph(if (favorites) R.drawable.ic_heart else R.drawable.ic_history, null, Modifier.size(48.dp), look.inkSoft)
                Spacer(Modifier.height(16.dp))
                Text(empty, color = look.inkSoft, style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        for ((day, songs) in days) {
            item("day $day") { Header(context.dayName(day), Modifier.padding(start = 28.dp, top = 22.dp, bottom = 6.dp).animateItem()) }
            items(songs, key = { if (favorites) -it.song.id else it.id }) { play ->
                SongRow(
                    play, if (favorites) play.song.id else play.id, swiped, service, Modifier.animateItem(),
                    onOpen = { nav.open(Page.OneSong(play.song.id)) }, onMore = { sheet = play },
                )
            }
        }
    }
    sheet?.let { play ->
        SongSheet(
            play, service, stringResource(if (favorites) R.string.remove_song else R.string.remove),
            onClose = { sheet = null }, onOpen = { nav.open(Page.OneSong(play.song.id)) }, onRemove = { remove(play, favorites) },
        )
    }
}

/** Takes one listen out of the history, or a whole song from the favourites, with a chance to undo it. */
@Composable
private fun rememberRemover(): (Play, Boolean) -> Unit {
    val history: History = LocalContext.current.songGlow.history
    val snack = LocalSnack.current
    val scope = rememberCoroutineScope()
    val removedSong = stringResource(R.string.removed_song)
    val removedOnce = stringResource(R.string.removed_history)
    val undo = stringResource(R.string.undo)
    return { play, favorites ->
        scope.launch {
            val song = history.song(play.song.id) ?: play.song
            val gone = if (favorites) history.removeSong(song.id) else listOf(play).also { history.removePlay(play.id) }
            val result = snack.showSnackbar(if (favorites) removedSong else removedOnce, undo, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) history.restore(song, gone)
        }
    }
}

@Composable
private fun SongRow(
    play: Play, id: Long, swiped: MutableState<Long?>, service: MusicApp?, modifier: Modifier, onOpen: () -> Unit, onMore: () -> Unit,
) {
    val context = LocalContext.current
    val history = context.songGlow.history
    val song = play.song
    val heart = { history.setFavorite(song.id, !song.isFavorite) }
    val share = { MusicApps.share(context, song) }
    val listen = { MusicApps.open(context, song, service?.packageName); Unit }
    val heartText = stringResource(if (song.isFavorite) R.string.remove_favorite else R.string.add_favorite)
    val shareText = stringResource(R.string.share)
    val listenText = service?.let { stringResource(R.string.play_in, it.name) } ?: stringResource(R.string.play)

    SwipeRow(id, swiped, modifier.padding(horizontal = 12.dp), actions = { width ->
        SwipeAction(R.drawable.ic_share, shareText, look.cardHigh, look.ink, width) { swiped.value = null; share() }
        SwipeAction(if (song.isFavorite) R.drawable.ic_heart_minus else R.drawable.ic_heart_plus, heartText, look.cardHigh, look.ink, width) { swiped.value = null; heart() }
        SwipeAction(R.drawable.ic_play, listenText, look.accent, look.onAccent, width) { swiped.value = null; listen() }
    }) { open ->
        Surface(
            onOpen, Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp), color = if (open) look.card else Color.Transparent,
        ) {
            Row(
                Modifier.padding(start = 12.dp, top = 11.dp, bottom = 11.dp, end = 4.dp).semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(shareText) { share(); true }, CustomAccessibilityAction(heartText) { heart(); true },
                        CustomAccessibilityAction(listenText) { listen(); true },
                    )
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(song, 58.dp, 14.dp)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ArtistAndTime(song.artist, context.clock(play.at))
                }
                CornerButton(R.drawable.ic_more, stringResource(R.string.more_about, song.title), back = Color.Transparent, size = 46.dp, onClick = onMore)
            }
        }
    }
}

/** A long artist name is cut short, never the time. */
@Composable
private fun ArtistAndTime(artist: String, time: String) {
    val whole = stringResource(R.string.artist_and_time, artist, time)
    // Languages may put the two in either order, so only the artist's own part gives way.
    val at = whole.indexOf(artist)
    val style = MaterialTheme.typography.bodyMedium
    Row(Modifier.clearAndSetSemantics { contentDescription = whole }) {
        if (at > 0) Text(whole.substring(0, at), color = look.inkSoft, style = style, maxLines = 1)
        Text(artist, Modifier.weight(1f, fill = false), color = look.inkSoft, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(whole.substring(at + artist.length), color = look.inkSoft, style = style, maxLines = 1)
    }
}

@Composable
private fun SwipeAction(icon: Int, label: String, back: Color, ink: Color, width: Float, onClick: () -> Unit) {
    Surface(onClick, Modifier.width(ACTION * width).fillMaxHeight(), shape = CircleShape, color = back, contentColor = ink) {
        Box(contentAlignment = Alignment.Center) { if (width > 0.5f) Glyph(icon, label) }
    }
}

private val ACTION = 50.dp
private val ACTIONS_WIDTH = ACTION * 3 + 3.dp * 3

/** A row that can be pushed aside to uncover buttons. Only one is open at a time. */
@Composable
private fun SwipeRow(
    id: Long, swiped: MutableState<Long?>, modifier: Modifier = Modifier, actions: @Composable (width: Float) -> Unit, content: @Composable (open: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val shift = remember { Animatable(0f) }
    val full = with(LocalDensity.current) { ACTIONS_WIDTH.toPx() }
    LaunchedEffect(swiped.value) { if (swiped.value != id && shift.value != 0f) shift.animateTo(0f) }
    val drag = rememberDraggableState { by ->
        // Past the buttons it resists, like a stretched band.
        val step = if (shift.value + by < -full) by * 0.25f else by
        scope.launch { shift.snapTo((shift.value + step).coerceAtMost(0f)) }
    }
    Box(modifier.draggable(drag, Orientation.Horizontal, onDragStarted = { swiped.value = id }, onDragStopped = { speed ->
        val open = if (abs(speed) > 400) speed < 0 else shift.value < -full / 2
        if (!open) swiped.value = null
        scope.launch { shift.animateTo(if (open) -full else 0f, initialVelocity = speed) }
    })) {
        val open = shift.value < -1f
        if (open) Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End)) { actions((-shift.value / full).coerceIn(0f, 1f)) }
        Box(Modifier.offset { IntOffset(shift.value.roundToInt(), 0) }) { content(open) }
    }
}
