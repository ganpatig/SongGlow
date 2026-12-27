package dev.earshot.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.Edition
import dev.earshot.R
import dev.earshot.data.Getting
import dev.earshot.data.LockPlace
import dev.earshot.songGlow
import dev.earshot.engine.PackIndex
import dev.earshot.music.MusicApps
import dev.earshot.surface.LineService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The few things Android needs a yes for, one card each. The next one to do is always open. */
@Composable
fun SetupPage(nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val ticks by app.prefs.changes.collectAsStateWithLifecycle()
    var visits by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { visits++ }
    var choosing by remember { mutableStateOf(false) }
    var skipped by rememberSaveable { mutableStateOf("") }

    val askMic = rememberAskToListen(nav) { visits++; app.refresh() }
    val mic = remember(visits) { context.mayUseMicrophone() }
    val access = remember(visits) { LineService.isOn(context) }
    val battery = remember(visits) { context.isUnrestricted() }
    val service = remember(ticks, visits) { app.prefs.musicApp.ifEmpty { null }?.let { MusicApps.chosen(context, it) } }

    // The songs for this region. Without a connection there is nothing to choose, and they come by themselves later.
    val packs = app.library.packs
    val here by packs.here.collectAsStateWithLifecycle()
    val offers by packs.offers.collectAsStateWithLifecycle()
    val getting by packs.getting.collectAsStateWithLifecycle()
    LaunchedEffect(visits) { withContext(Dispatchers.IO) { packs.isFresh() } }
    val offer = remember(offers, ticks) { PackIndex.nearest(app.country(), offers.map { it.region })?.let(packs::offer) }
    val get = rememberGetter()

    val steps = listOfNotNull(
        Step("mic", R.drawable.ic_mic, R.string.setup_mic, stringResource(R.string.setup_mic_text), mic && app.prefs.agreedToListen, R.string.setup_mic_button, act = askMic),
        Step("access", R.drawable.ic_lock, R.string.setup_access, stringResource(R.string.setup_access_text), access && app.prefs.agreedToDraw, R.string.setup_access_button) { askToDraw(context, nav) },
        Step("battery", R.drawable.ic_battery, R.string.setup_battery, stringResource(R.string.setup_battery_text), battery, R.string.allow) { context.askForUnrestricted() }
            .takeIf { Edition.ASKS_FOR_BATTERY && (battery || needsUnrestricted || app.prefs.heldLately(unrestricted = false) > 0) },
        offer?.let {
            val text = stringResource(R.string.setup_songs_text, regionName(it.region), Formatter.formatShortFileSize(context, it.size))
            Step("songs", R.drawable.ic_library, R.string.setup_songs, text, it.region in here, R.string.pack_get, gettingText(getting[it.region]?.takeIf { g -> g is Getting.Loading })) { get(it.region) }
        },
        Step("service", R.drawable.ic_play, R.string.setup_service, stringResource(R.string.setup_service_text), service != null, R.string.choose) { choosing = true },
    )
    val next = steps.firstOrNull { !it.done && it.busy == null && it.id !in skipped.split(',') }
    val finish = {
        app.prefs.setupDone = true
        app.refresh()
        nav.back()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 36.dp, bottom = 28.dp).padding(navigationBar())) {
        Box(Modifier.padding(start = 12.dp).size(64.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_note, null, Modifier.size(34.dp), look.onAccent) }
        Text(
            stringResource(R.string.setup_title), Modifier.padding(start = 12.dp, top = 22.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Medium,
        )
        Text(stringResource(R.string.setup_text), Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 22.dp), color = look.inkSoft, style = MaterialTheme.typography.bodyLarge)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (step in steps) StepCard(step, open = step == next, onSkip = if (step.id == "mic" && !Edition.EXPLAINS_FIRST) null else ({ skipped += ",${step.id}" })) {
                if (step.id == "access") AccessHelp()
            }
        }
        Button(finish, Modifier.fillMaxWidth().padding(top = 22.dp).heightIn(min = 58.dp), enabled = mic || Edition.EXPLAINS_FIRST) {
            Text(stringResource(if (next == null) R.string.setup_done else R.string.setup_finish), style = MaterialTheme.typography.titleMedium)
        }
        if (!mic && !Edition.EXPLAINS_FIRST) Text(stringResource(R.string.setup_need_mic), Modifier.padding(12.dp), color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
    }
    if (choosing) MusicAppDialog(app) { choosing = false }
}

/** @param busy says how it is going while there is nothing to do but wait */
private class Step(val id: String, val icon: Int, val title: Int, val text: String, val done: Boolean, val button: Int, val busy: String? = null, val act: () -> Unit)

@Composable
private fun StepCard(step: Step, open: Boolean, onSkip: (() -> Unit)?, extra: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = if (open) look.cardHigh else look.card) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(if (step.done) look.accent else look.back), contentAlignment = Alignment.Center,
                ) { Glyph(if (step.done) R.drawable.ic_check else step.icon, if (step.done) stringResource(R.string.done) else null, tint = if (step.done) look.onAccent else look.accent) }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(step.title), style = MaterialTheme.typography.titleMedium)
                    if (step.busy != null && !step.done) Text(step.busy, color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
                }
                if (!open && !step.done && step.busy == null) TextButton(step.act) { Text(stringResource(step.button)) }
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(step.text, color = look.ink, style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(step.act) { Text(stringResource(step.button)) }
                        if (onSkip != null) TextButton(onSkip) { Text(stringResource(R.string.skip)) }
                    }
                    extra()
                }
            }
        }
    }
}

/** Whether the accessibility service is switched on but Android keeps it stopped. */
@Composable
fun rememberStopped(visits: Int): State<Boolean> {
    val context = LocalContext.current
    val running by LineService.running.collectAsStateWithLifecycle()
    return produceState(false, visits, running) { value = false; LineService.awaitStopped(context); value = true }
}

/** Opens the accessibility list, with our entry highlighted on phones that support it. */
fun Context.openAccessibility() {
    val me = LineService.name(this).flattenToString()
    openSettings(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", me)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", me) })
    )
}

/**
 * Android 17 lets the checks run on time and go online even in deep sleep. Older versions put them off without this, and
 * Samsung's phones freeze apps on top of that, accessibility services included.
 */
val needsUnrestricted = LockPlace.onGalaxy || Build.VERSION.SDK_INT < 37

fun Context.isUnrestricted() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
