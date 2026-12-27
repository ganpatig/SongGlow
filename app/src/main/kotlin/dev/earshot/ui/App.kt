package dev.earshot.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.R
import dev.earshot.data.Song
import dev.earshot.songGlow
import dev.earshot.listen.Search
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SongGlowApp(nav: Nav) {
    val snack = remember { SnackbarHostState() }
    val kept = rememberSaveableStateHolder()
    BackHandler(nav.page != null && (nav.page != Page.Setup || nav.depth > 1)) { nav.back() }
    CompositionLocalProvider(LocalContentColor provides look.ink, LocalSnack provides snack) {
        Box(Modifier.fillMaxSize().background(look.back)) {
            AnimatedContent(
                targetState = nav.depth to nav.page,
                transitionSpec = {
                    val way = if (targetState.first >= initialState.first) 1 else -1
                    (fadeIn(tween(200, 60)) + slideInHorizontally(tween(300)) { way * it / 10 }) togetherWith
                        (fadeOut(tween(120)) + slideOutHorizontally(tween(300)) { -way * it / 10 })
                },
                contentKey = { it.second },
                label = "page",
            ) { (_, page) ->
                kept.SaveableStateProvider(page?.toString() ?: "tabs") {
                    when (page) {
                        null -> Tabs(nav)
                        Page.Setup -> SetupPage(nav)
                        Page.AskToListen, Page.AskToDraw -> AskPage(page, nav)
                        Page.Settings -> SettingsPage(nav)
                        Page.Library -> LibraryPage(nav)
                        Page.Songs -> SongsPage(nav)
                        Page.Battery -> BatteryPage(nav)
                        Page.Privacy -> PrivacyPage(nav)
                        Page.Licences -> LicencesPage(nav)
                        is Page.OneSong -> SongPage(page.id, nav)
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 100.dp))
        }
    }
}

@Composable
private fun Tabs(nav: Nav) {
    val app = LocalContext.current.songGlow
    val kept = rememberSaveableStateHolder()
    val settings by app.prefs.changes.collectAsStateWithLifecycle()
    val history by app.history.changes.collectAsStateWithLifecycle()
    val search by app.listener.search.collectAsStateWithLifecycle()
    val showing by app.listener.showing.collectAsStateWithLifecycle()
    val fresh by produceState(0, settings, history) { value = withContext(Dispatchers.IO) { app.history.countSince(app.prefs.historySeenAt) } }

    // The back arrow puts a song away until a different one comes along.
    var putAway by rememberSaveable { mutableLongStateOf(0L) }
    val found = (search as? Search.Found)?.song
    val song = when {
        search == Search.Listening || search is Search.Nothing -> null
        else -> found ?: showing?.song?.takeIf { it.id != putAway }
    }
    val colors = if (nav.tab == Tab.LISTEN && song != null) coverColors(current(song)) else null
    val startSearch = rememberSearch { putAway = 0; nav.show(Tab.LISTEN) }
    fun goHome() {
        putAway = song?.id ?: 0
        app.listener.clearSearch()
    }

    BackHandler(nav.tab != Tab.LISTEN || song != null || search == Search.Listening) {
        when {
            nav.tab != Tab.LISTEN -> nav.show(Tab.LISTEN)
            search == Search.Listening -> app.listener.cancelSearch()
            else -> goHome()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(nav.tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) }, label = "tab") { tab ->
            kept.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.LISTEN -> ListenTab(search, song, colors, showing?.song?.id == song?.id, startSearch, ::goHome, nav)
                    Tab.HISTORY -> HistoryTab(nav)
                    Tab.FAVORITES -> FavoritesTab(nav)
                }
            }
        }
        Toolbar(
            nav.tab, fresh, colors,
            withSearch = nav.tab != Tab.LISTEN || song != null,
            onTab = { if (it == nav.tab && it == Tab.LISTEN && song != null) goHome() else nav.show(it) },
            onSearch = startSearch,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 22.dp),
        )
    }
}

/** The floating toolbar, with a button beside it for starting a search from anywhere. */
@Composable
private fun Toolbar(
    tab: Tab, fresh: Int, cover: CoverColors?, withSearch: Boolean, onTab: (Tab) -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier,
) {
    val accent by animateColorAsState(cover?.accent ?: look.accent, label = "accent")
    val onAccent = cover?.onAccent ?: look.onAccent
    val bar by animateColorAsState(cover?.bar ?: look.card, label = "bar")
    val ink = if (cover != null) ON_COVER else look.inkSoft
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = bar, shadowElevation = 3.dp) {
            Row(Modifier.padding(7.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TabButton(R.drawable.ic_wave, stringResource(R.string.tab_listen), tab == Tab.LISTEN, accent, onAccent, ink) { onTab(Tab.LISTEN) }
                TabButton(R.drawable.ic_history, stringResource(R.string.history), tab == Tab.HISTORY, accent, onAccent, ink, if (tab == Tab.HISTORY) 0 else fresh) { onTab(Tab.HISTORY) }
                TabButton(if (tab == Tab.FAVORITES) R.drawable.ic_heart_filled else R.drawable.ic_heart, stringResource(R.string.favorites), tab == Tab.FAVORITES, accent, onAccent, ink) { onTab(Tab.FAVORITES) }
            }
        }
        AnimatedVisibility(withSearch, enter = expandHorizontally() + fadeIn() + scaleIn(), exit = shrinkHorizontally() + fadeOut() + scaleOut()) {
            Surface(onSearch, Modifier.padding(start = 10.dp), shape = RoundedCornerShape(20.dp), color = accent, contentColor = onAccent, shadowElevation = 3.dp) {
                Box(Modifier.size(62.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_note, stringResource(R.string.tap_to_see), Modifier.size(28.dp)) }
            }
        }
    }
}

@Composable
private fun TabButton(icon: Int, label: String, selected: Boolean, accent: Color, onAccent: Color, ink: Color, count: Int = 0, onClick: () -> Unit) {
    val back by animateColorAsState(if (selected) accent else accent.copy(alpha = 0f), label = "tab")
    Box(
        Modifier.size(50.dp).clip(CircleShape).background(back).selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val fresh = if (count > 0) pluralStringResource(R.plurals.new_songs, count, count) else null
        BadgedBox(badge = {
            if (count > 0) Badge(Modifier.semantics { contentDescription = fresh!! }, containerColor = accent, contentColor = onAccent) { Text(if (count > 99) "99+" else "$count") }
        }) { Glyph(icon, label, tint = if (selected) onAccent else ink) }
    }
}

/** Starts a search, asking for the microphone first if needed. */
@Composable
fun rememberSearch(onStart: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val go = { onStart(); context.songGlow.listener.search() }
    val ask = rememberPermission(Manifest.permission.RECORD_AUDIO) { granted -> if (granted) go() }
    return { if (context.mayUseMicrophone()) go() else ask() }
}

/** Asks for [permission]. Once Android stops showing its question, opens the app's settings instead. */
@Composable
fun rememberPermission(permission: String, onAnswer: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onAnswer(granted)
        // Nobody answers this fast: the question was never shown.
        if (!granted && SystemClock.elapsedRealtime() - askedAt < 400) context.openAppInfo()
    }
    return { askedAt = SystemClock.elapsedRealtime(); launcher.launch(permission) }
}

fun Context.mayUseMicrophone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun Context.openAppInfo() = openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** Opens a settings screen, or the settings app itself on phones that do not have that screen. */
fun Context.openSettings(intent: Intent) {
    runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** The stored version of [song], which changes when it becomes a favourite or its details arrive. */
@Composable
fun current(song: Song): Song {
    val app = LocalContext.current.songGlow
    val ticks by app.history.changes.collectAsStateWithLifecycle()
    val stored by produceState(song, song, ticks) { value = withContext(Dispatchers.IO) { app.history.song(song.id) } ?: song }
    return stored
}
