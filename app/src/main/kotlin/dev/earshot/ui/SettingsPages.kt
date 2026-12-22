package dev.earshot.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.BuildConfig
import dev.earshot.SongGlow
import dev.earshot.R
import dev.earshot.data.History
import dev.earshot.data.LockPlace
import dev.earshot.songGlow
import dev.earshot.engine.Pace
import dev.earshot.listen.EarService
import dev.earshot.listen.Resting
import dev.earshot.music.DeviceMusic
import dev.earshot.music.MusicApps
import dev.earshot.surface.SongWidget
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsPage(nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val prefs = app.prefs
    val ticks by prefs.changes.collectAsStateWithLifecycle()
    // Permissions and system switches may have changed while we were away.
    var visits by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { visits++ }
    var choosing by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    fun change(action: () -> Unit) { action(); app.listener.refreshSoon() }

    PageColumn(stringResource(R.string.settings), nav::back, end = {
        Box {
            CornerButton(R.drawable.ic_more, stringResource(R.string.more), back = Color.Transparent) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp), containerColor = look.card) {
                DropdownMenuItem({ Text(stringResource(R.string.privacy)) }, { menu = false; nav.open(Page.Privacy) }, leadingIcon = { Glyph(R.drawable.ic_shield, null) })
                DropdownMenuItem({ Text(stringResource(R.string.licences)) }, { menu = false; nav.open(Page.Licences) }, leadingIcon = { Glyph(R.drawable.ic_library, null) })
                DropdownMenuItem({ Text(stringResource(R.string.setup_again)) }, { menu = false; nav.open(Page.Setup) }, leadingIcon = { Glyph(R.drawable.ic_check, null) })
            }
        }
    }) {
        StrongLine(stringResource(R.string.settings_intro), Modifier.padding(bottom = 18.dp))
        MainSwitch(prefs.enabled) { on ->
            change { prefs.enabled = on }
        }
        Status(app, visits, nav)

        Group(null,
            { SettingRow(it, stringResource(R.string.music_service), MusicApps.chosen(context, prefs.musicApp)?.name ?: stringResource(R.string.none_installed), onClick = { choosing = true }) },
        )
        Group(stringResource(R.string.lock_screen),
            { SwitchRow(it, stringResource(R.string.lock_show), stringResource(R.string.lock_show_text), prefs.lockScreen) { on -> prefs.lockScreen = on } },
            { SwitchRow(it, stringResource(R.string.always_on), stringResource(R.string.always_on_text), prefs.alwaysOn && prefs.lockScreen, prefs.lockScreen) { on -> prefs.alwaysOn = on } },
            { SwitchRow(it, stringResource(R.string.lock_search), stringResource(R.string.lock_search_text), prefs.lockSearchButton && prefs.lockScreen, prefs.lockScreen) { on -> prefs.lockSearchButton = on } },
            { PositionRow(it, app) },
            { SwitchRow(it, stringResource(R.string.search_on_open), stringResource(R.string.search_on_open_text), prefs.searchOnOpen) { on -> prefs.searchOnOpen = on } },
        )
        Group(stringResource(R.string.shortcuts),
            { SettingRow(it, stringResource(R.string.setup_tile), stringResource(R.string.setup_tile_text), onClick = { addTile(context) }) { AddLabel() } },
            { SettingRow(it, stringResource(R.string.widget), stringResource(R.string.widget_about), onClick = { addWidget(context) }) { AddLabel() } },
        )
        Group(stringResource(R.string.recognition),
            {
                val known by app.library.size.collectAsStateWithLifecycle()
                SettingRow(it, stringResource(R.string.library), pluralStringResource(R.plurals.library_songs, known, known), onClick = { nav.open(Page.Library) }) { Glyph(R.drawable.ic_next, null, tint = look.inkSoft) }
            },
            { SwitchRow(it, stringResource(R.string.cloud), stringResource(R.string.cloud_text), prefs.cloud) { on -> change { prefs.cloud = on } } },
            { SwitchRow(it, stringResource(R.string.cloud_mobile), stringResource(R.string.cloud_mobile_text), prefs.cloud && prefs.cloudOnMobile, prefs.cloud) { on -> change { prefs.cloudOnMobile = on } } },
            {
                val allowed = remember(visits) { DeviceMusic.isAllowed(context) }
                SwitchRow(it, stringResource(R.string.device_music), stringResource(R.string.device_music_text), prefs.deviceMusic && allowed) { on ->
                    prefs.deviceMusic = on
                    if (on && !allowed) context.openSettings(DeviceMusic.permissionScreen(context))
                }
            },
        )
        Group(stringResource(R.string.battery),
            { PaceRow(it, prefs.pace) { pace -> change { prefs.pace = pace } } },
            { SwitchRow(it, stringResource(R.string.listen_awake), stringResource(R.string.listen_awake_text), prefs.listenAwake) { on -> change { prefs.listenAwake = on } } },
            { SwitchRow(it, stringResource(R.string.pause_in_saver), null, prefs.pauseInSaver) { on -> change { prefs.pauseInSaver = on } } },
            { SettingRow(it, stringResource(R.string.battery_use), today(app, ticks), onClick = { nav.open(Page.Battery) }) { Glyph(R.drawable.ic_next, null, tint = look.inkSoft) } },
        )
        Group(null, { SettingRow(it, stringResource(R.string.clear_history), icon = R.drawable.ic_history_clear, ink = look.warn, onClick = { clearing = true }) })

        Glyph(R.drawable.ic_shield, null, Modifier.padding(start = 28.dp, top = 28.dp).size(24.dp), look.inkSoft)
        Paragraph(stringResource(R.string.privacy_short), Modifier.padding(top = 10.dp))
        TextButton({ nav.open(Page.Privacy) }, Modifier.padding(start = 16.dp, top = 4.dp)) { Text(stringResource(R.string.learn_more)) }
        Paragraph(stringResource(R.string.version, BuildConfig.VERSION_NAME), Modifier.padding(top = 4.dp))
    }

    if (choosing) MusicAppDialog(app) { choosing = false }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text(stringResource(R.string.clear_history_ask)) },
        text = { Text(stringResource(R.string.clear_history_text)) },
        confirmButton = { TextButton({ clearing = false; app.clearHistory() }) { Text(stringResource(R.string.clear), color = look.warn) } },
        dismissButton = { TextButton({ clearing = false }) { Text(stringResource(R.string.cancel)) } },
        containerColor = look.card,
    )
}

@Composable
private fun AddLabel() = Text(stringResource(R.string.add), color = look.accent, style = MaterialTheme.typography.labelLarge)

/** Asks the launcher to place the widget. */
private fun addWidget(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    if (manager.isRequestPinAppWidgetSupported) manager.requestPinAppWidget(ComponentName(context, SongWidget::class.java), null, null)
    else Toast.makeText(context, R.string.widget_by_hand, Toast.LENGTH_LONG).show()
}

@Composable
private fun MainSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val back = if (on) look.bold else look.card
    val ink = if (on) look.onBold else look.ink
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = CircleShape, color = back, contentColor = ink) {
        Row(
            Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 72.dp).padding(start = 28.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.use_app), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Toggle(on, onBold = on)
        }
    }
}

/** One line on what SongGlow is doing right now, or a button when it cannot do its job. */
@Composable
private fun Status(app: SongGlow, visits: Int, nav: Nav) {
    val resting by app.listener.resting.collectAsStateWithLifecycle()
    val ticks by app.prefs.changes.collectAsStateWithLifecycle()
    if (resting == Resting.NO_PERMISSION || resting == Resting.NOT_SET_UP) {
        return Notice(stringResource(R.string.setup_needed), stringResource(R.string.setup_needed_text)) { nav.open(Page.Setup) }
    }
    val context = LocalContext.current
    val free = remember(visits) { context.isUnrestricted() }
    val held = remember(ticks, visits) { app.prefs.heldLately(free) }
    if (held > 0) Notice(stringResource(R.string.held), stringResource(if (free) R.string.held_anyway else R.string.held_text, hours(held))) {
        if (free) context.openSettings(Intent(Intent.ACTION_POWER_USAGE_SUMMARY)) else context.askForUnrestricted()
    }
    val why = resting.text ?: run {
        val last = remember(ticks, visits) { app.prefs.lastCheckAt }
        val awake = app.prefs.listenAwake
        if (last == 0L) stringResource(if (awake) R.string.status_soon else R.string.status_soon_off)
        else stringResource(
            if (awake) R.string.status_listening else R.string.status_listening_off,
            DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS).toString(),
        )
    }
    Paragraph(why, Modifier.padding(top = 12.dp))
}

/** Something that needs a hand, and the way there. */
@Composable
private fun Notice(title: String, text: String, onClick: () -> Unit) {
    Surface(onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp), shape = RoundedCornerShape(24.dp), color = look.card, border = BorderStroke(1.dp, look.warn)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
            }
            Glyph(R.drawable.ic_next, null, tint = look.inkSoft)
        }
    }
}

private val Resting.text: String?
    @Composable get() = when (this) {
        Resting.NO, Resting.SCREEN_ON, Resting.NO_PERMISSION, Resting.NOT_SET_UP -> null
        Resting.SWITCHED_OFF -> stringResource(R.string.rest_off)
        Resting.BATTERY_SAVER -> stringResource(R.string.rest_saver)
        Resting.LOW_BATTERY -> stringResource(R.string.rest_low)
        Resting.PHONE_PLAYING -> stringResource(R.string.rest_playing)
        Resting.IN_CALL -> stringResource(R.string.rest_call)
        Resting.MIC_BUSY -> stringResource(R.string.rest_mic_busy)
        Resting.MIC_OFF -> stringResource(R.string.rest_mic_off)
    }

/** Where the song sits on the lock screen, with a small picture that moves along. */
@Composable
private fun PositionRow(shape: Shape, app: SongGlow) {
    var open by remember { mutableStateOf(false) }
    var at by remember { mutableFloatStateOf(app.prefs.lockBottomDp.toFloat()) }
    Surface(Modifier.fillMaxWidth(), shape = shape, color = look.card) {
        Column {
            SettingRow(RoundedCornerShape(0.dp), stringResource(R.string.lock_position), stringResource(R.string.lock_position_text), onClick = { open = !open })
            AnimatedVisibility(open) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    LockPicture(at)
                    Column(Modifier.weight(1f)) {
                        Slider(
                            at, { at = it }, valueRange = 24f..520f, onValueChangeFinished = { app.prefs.lockBottomDp = at.roundToInt() },
                            modifier = Modifier.semantics { stateDescription = "${at.roundToInt()} dp" },
                        )
                        Text(stringResource(R.string.lock_position_hint), color = look.inkSoft, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun LockPicture(bottomDp: Float) {
    // Drawn to scale for a screen about 880 dp tall.
    val unit = 196f / 880f
    Box(
        Modifier.height(196.dp).aspectRatio(0.47f).clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(look.bold, look.onBold)))
            .border(2.dp, look.inkSoft, RoundedCornerShape(16.dp)),
    ) {
        Text("9:41", Modifier.align(Alignment.TopCenter).padding(top = 24.dp), color = Color.White, fontSize = 22.sp)
        val faint = Color.White.copy(alpha = 0.35f)
        Box(Modifier.align(Alignment.BottomCenter).offset(y = (-(if (LockPlace.onGalaxy) 154 else 164) * unit).dp).size(15.dp).border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape))
        // The Now Bar between its two shortcuts.
        if (LockPlace.onGalaxy) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 5.dp).offset(y = (-30 * unit).dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).background(faint, CircleShape))
            Box(Modifier.size(52.dp, 13.dp).background(faint, CircleShape))
            Box(Modifier.size(10.dp).background(faint, CircleShape))
        }
        Row(Modifier.align(Alignment.BottomCenter).offset(y = (-bottomDp * unit).dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Glyph(R.drawable.ic_note, null, Modifier.size(10.dp), Color.White)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(Modifier.width(34.dp).height(3.dp).background(Color.White, CircleShape))
                Box(Modifier.width(24.dp).height(2.dp).background(Color.White.copy(alpha = 0.7f), CircleShape))
            }
        }
    }
}

@Composable
private fun PaceRow(shape: Shape, pace: Pace, onPick: (Pace) -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = shape, color = look.card) {
        Column(Modifier.padding(18.dp)) {
            Text(stringResource(R.string.pace), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(CircleShape).background(look.back).padding(4.dp)) {
                for (p in Pace.entries) {
                    val on = p == pace
                    Box(
                        Modifier.weight(1f).clip(CircleShape).background(if (on) look.accent else Color.Transparent).selectable(on, role = Role.RadioButton) { onPick(p) }.padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(p.label), color = if (on) look.onAccent else look.inkSoft, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
                }
            }
            Text(stringResource(pace.about), Modifier.padding(top = 10.dp), color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private val Pace.label: Int
    get() = when (this) { Pace.SAVER -> R.string.pace_saver; Pace.BALANCED -> R.string.pace_balanced; Pace.QUICK -> R.string.pace_quick }
private val Pace.about: Int
    get() = when (this) { Pace.SAVER -> R.string.pace_saver_text; Pace.BALANCED -> R.string.pace_balanced_text; Pace.QUICK -> R.string.pace_quick_text }

/** Picks the music app songs open in. */
@Composable
fun MusicAppDialog(app: SongGlow, onClose: () -> Unit) {
    val context = LocalContext.current
    val apps = remember { MusicApps.installed(context) }
    val chosen = MusicApps.chosen(context, app.prefs.musicApp)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.music_service)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (apps.isEmpty()) Text(stringResource(R.string.no_music_apps))
                for (a in apps) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).selectable(a == chosen, role = Role.RadioButton) { app.prefs.musicApp = a.packageName; onClose() }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AppIcon(a, 36.dp)
                    Text(a.name, Modifier.weight(1f), color = look.ink, style = MaterialTheme.typography.titleMedium)
                    RadioButton(a == chosen, null)
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(if (apps.isEmpty()) R.string.ok else R.string.cancel)) } },
        containerColor = look.card,
    )
}

// ---- What it costs ----

@Composable
private fun today(app: SongGlow, ticks: Int): String {
    val usage by produceState<History.Usage?>(null, ticks) { value = withContext(Dispatchers.IO) { app.history.usage(1).firstOrNull()?.takeIf { it.day == LocalDate.now().toEpochDay() } } }
    val u = usage ?: return stringResource(R.string.usage_none)
    return stringResource(R.string.usage_today, u.checks, minutes(u.micMs))
}

private fun hours(ms: Long): String =
    MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.WIDE).run {
        val minutes = ms / 60_000
        val h = Measure(minutes / 60, MeasureUnit.HOUR)
        val m = Measure(minutes % 60, MeasureUnit.MINUTE)
        if (minutes < 60) formatMeasures(m) else if (minutes % 60 == 0L || minutes >= 600) formatMeasures(h) else formatMeasures(h, m)
    }

private fun minutes(ms: Long): String = if (ms < 60_000) "${ms / 1000} s" else "%.1f min".format(ms / 60_000f)

@Composable
fun BatteryPage(nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    val ticks by app.prefs.changes.collectAsStateWithLifecycle()
    val days by produceState(emptyList<History.Usage>(), ticks) { value = withContext(Dispatchers.IO) { app.history.usage(14) } }
    PageColumn(stringResource(R.string.battery_use), nav::back) {
        Paragraph(stringResource(R.string.battery_about), Modifier.padding(bottom = 8.dp))
        val most = days.maxOfOrNull { it.micMs }?.coerceAtLeast(60_000) ?: 60_000
        if (days.isEmpty()) Paragraph(stringResource(R.string.usage_none), Modifier.padding(top = 16.dp))
        Group(null, *days.map { u ->
            @Composable { shape: Shape ->
                Surface(Modifier.fillMaxWidth(), shape = shape, color = look.card) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row {
                            Text(context.dayName(LocalDate.ofEpochDay(u.day)), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text(minutes(u.micMs), style = MaterialTheme.typography.titleMedium)
                        }
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(look.cardHigh)) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth((u.micMs.toFloat() / most).coerceIn(0.01f, 1f)).clip(CircleShape).background(look.accent))
                        }
                        Text(stringResource(R.string.usage_line, u.checks, u.songs, u.local, u.lookups), color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }.toTypedArray())
        Group(null, {
            SettingRow(it, stringResource(R.string.battery_system), stringResource(R.string.battery_system_text), onClick = { context.openAppInfo() }) { Glyph(R.drawable.ic_open, null, tint = look.inkSoft) }
        })
    }
}

// ---- Words ----

@Composable
fun PrivacyPage(nav: Nav) {
    val context = LocalContext.current
    // Coming back from a system screen may have changed these.
    var visits by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { visits++ }
    val mic = remember(visits) { context.mayUseMicrophone() }
    val access = remember(visits) { EarService.isOn(context) }
    val battery = remember(visits) { context.isUnrestricted() }
    val needed = remember(visits) { needsUnrestricted || context.songGlow.prefs.heldLately(unrestricted = false) > 0 }
    val songs = remember(visits) { DeviceMusic.isAllowed(context) }
    PageColumn(stringResource(R.string.privacy), nav::back) {
        Group(stringResource(R.string.may_use),
            { Allowed(it, R.drawable.ic_mic, R.string.setup_mic, R.string.may_use_mic, mic) { context.openAppInfo() } },
            { Allowed(it, R.drawable.ic_lock, R.string.may_use_access, R.string.may_use_access_text, access) { context.openAccessibility() } },
            { Allowed(it, R.drawable.ic_battery, R.string.setup_battery, if (needed) R.string.may_use_battery else R.string.may_use_battery_not, battery) { if (battery) context.openAppInfo() else context.askForUnrestricted() } },
            { Allowed(it, R.drawable.ic_headphones, R.string.device_music, R.string.may_use_songs, songs) { context.openSettings(DeviceMusic.permissionScreen(context)) } },
        )
        Paragraph(stringResource(R.string.never_asks), Modifier.padding(top = 12.dp))
        Group(null, {
            SettingRow(it, stringResource(R.string.own_record), stringResource(R.string.own_record_text), R.drawable.ic_shield, onClick = { context.openSettings(Intent(Settings.ACTION_PRIVACY_SETTINGS)) }) { Glyph(R.drawable.ic_open, null, tint = look.inkSoft) }
        })
        for ((title, text) in listOf(
            R.string.privacy_mic to R.string.privacy_mic_text, R.string.privacy_sent to R.string.privacy_sent_text, R.string.privacy_kept to R.string.privacy_kept_text,
            R.string.privacy_access to R.string.privacy_access_text, R.string.privacy_dot to R.string.privacy_dot_text,
        )) {
            StrongLine(stringResource(title), Modifier.padding(top = 18.dp))
            Paragraph(stringResource(text), Modifier.padding(top = 6.dp))
        }
    }
}

/** One thing Android lets the app do, whether it currently may, and the way to the system's own switch for it. */
@Composable
private fun Allowed(shape: Shape, icon: Int, title: Int, text: Int, on: Boolean, onClick: () -> Unit) =
    SettingRow(shape, stringResource(title), stringResource(text), icon, onClick = onClick) {
        Text(stringResource(if (on) R.string.on else R.string.off), color = if (on) look.accent else look.inkSoft, style = MaterialTheme.typography.labelLarge)
    }

@Composable
fun LicencesPage(nav: Nav) {
    PageColumn(stringResource(R.string.licences), nav::back) {
        Paragraph(stringResource(R.string.licences_own), Modifier.padding(bottom = 10.dp))
        Group(null, *LICENCES.map { (name, text) -> @Composable { shape: Shape -> SettingRow(shape, name, text) } }.toTypedArray())
    }
}

private val LICENCES = listOf(
    "AcoustID" to "The fingerprints in the song packs, made by its contributors. CC BY-SA 3.0, and so are the packs",
    "MusicBrainz and Wikidata" to "What the songs are called. CC0",
    "Free Music Archive, LibriSpeech and RIRS_NOISES" to "The music, voices and rooms the listening network has learned from. Creative Commons and Apache 2.0",
    "Chromaprint" to "How AcoustID describes sound, by Lukáš Lalinský. The packs are read with a program of our own",
    "SongRec" to "The way peaks are picked and packed follows this project by Marin Moulinier. GPL 3.0",
    "YAMNet" to "Google's sound classifier, which tells music from other sounds. Apache 2.0",
    "LiteRT" to "Runs both networks on the phone. Apache 2.0",
    "Jetpack Compose and AndroidX" to "The Android Open Source Project. Apache 2.0",
    "Kotlin and kotlinx.coroutines" to "JetBrains and contributors. Apache 2.0",
    "Coil" to "Loads artwork. Coil Contributors. Apache 2.0",
    "OkHttp and Okio" to "Square, Inc. Apache 2.0",
    "Material Icons" to "Google. Apache 2.0",
)
