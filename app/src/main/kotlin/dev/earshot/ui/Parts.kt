package dev.earshot.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.earshot.Edition
import dev.earshot.R
import dev.earshot.data.Song
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

val LocalSnack = staticCompositionLocalOf<SnackbarHostState> { error("No snackbar") }

@Composable
fun Glyph(icon: Int, label: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), label, modifier.size(24.dp), tint)

/** The round buttons in the corners of a screen. */
@Composable
fun CornerButton(
    icon: Int, label: String, modifier: Modifier = Modifier, back: Color = look.card, ink: Color = look.inkSoft, size: Dp = 44.dp, onClick: () -> Unit,
) {
    Surface(onClick = onClick, modifier = modifier, shape = CircleShape, color = back, contentColor = ink) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) { Glyph(icon, label) }
    }
}

/** Cover art, with a note standing in until there is one. */
@Composable
fun Cover(song: Song, size: Dp, corner: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(look.cardHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_note), null, Modifier.size(size * 0.42f), look.inkSoft)
        Edition.cover(song)?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
fun TopRow(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 80.dp).padding(start = if (onBack == null) 28.dp else 20.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (onBack != null) CornerButton(R.drawable.ic_back, stringResource(R.string.back), onClick = onBack)
        Text(
            title, Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        end()
    }
}

/** A screen that opens over the tabs: title on top, content scrolling beneath. */
@Composable
fun PageColumn(title: String, onBack: () -> Unit, end: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopRow(title, onBack = onBack, end = end)
        val scroll = rememberScrollState()
        val back = look.back
        Column(
            Modifier.weight(1f).drawWithContent {
                drawContent()
                // Rows fade out under the title instead of being cut off.
                val fade = minOf(scroll.value.toFloat(), 18.dp.toPx())
                if (fade > 0f) drawRect(Brush.verticalGradient(0f to back, 1f to back.copy(alpha = 0f), endY = fade), size = Size(size.width, fade))
            }.verticalScroll(scroll).padding(bottom = 32.dp).padding(navigationBar())
        ) { content() }
    }
}

@Composable
fun navigationBar(): PaddingValues = WindowInsets.navigationBars.asPaddingValues()

/** Rows that belong together: a small gap between them and large corners around the outside. */
@Composable
fun Group(header: String? = null, vararg rows: @Composable (Shape) -> Unit) {
    if (header != null) Header(header, Modifier.padding(start = 28.dp, top = 24.dp, bottom = 10.dp))
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = if (header == null) 14.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        rows.forEachIndexed { i, row ->
            val top = if (i == 0) 24.dp else 5.dp
            val bottom = if (i == rows.lastIndex) 24.dp else 5.dp
            row(RoundedCornerShape(top, top, bottom, bottom))
        }
    }
}

@Composable
fun Header(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, color = look.accent, style = MaterialTheme.typography.titleSmall)

@Composable
fun SettingRow(
    shape: Shape, title: String, text: String? = null, icon: Int? = null, ink: Color = look.ink, onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {},
) {
    val body = @Composable { RowBody(title, text, icon, ink, end) }
    if (onClick != null) Surface(onClick, Modifier.fillMaxWidth(), shape = shape, color = look.card, content = body)
    else Surface(Modifier.fillMaxWidth(), shape = shape, color = look.card, content = body)
}

@Composable
fun SwitchRow(shape: Shape, title: String, text: String? = null, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = shape, color = look.card) {
        Box(Modifier.toggleable(on, enabled, Role.Switch, onValueChange = onChange)) {
            RowBody(title, text, null, if (enabled) look.ink else look.inkSoft) { Toggle(on, enabled) }
        }
    }
}

@Composable
private fun RowBody(title: String, text: String?, icon: Int?, ink: Color, end: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (icon != null) Glyph(icon, null, tint = ink)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = ink, style = MaterialTheme.typography.titleMedium)
            if (text != null) Text(text, color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
        }
        end()
    }
}

/** Only the picture of a switch: the whole row it sits on is what can be pressed. */
@Composable
fun Toggle(on: Boolean, enabled: Boolean = true, onBold: Boolean = false) {
    val track = if (onBold) look.onBold.copy(alpha = 0.22f) else look.accent
    val thumb = if (onBold) look.onBold else look.onAccent
    Switch(
        on, null, Modifier.clearAndSetSemantics {}, enabled = enabled,
        thumbContent = if (on) ({ Glyph(R.drawable.ic_check, null, Modifier.size(16.dp), if (onBold) look.bold else look.accent) }) else null,
        colors = SwitchDefaults.colors(checkedTrackColor = track, checkedThumbColor = thumb, uncheckedTrackColor = look.cardHigh),
    )
}

@Composable
fun Paragraph(text: String, modifier: Modifier = Modifier, color: Color = look.inkSoft) =
    Text(text, modifier.padding(horizontal = 28.dp), color = color, style = MaterialTheme.typography.bodyMedium)

@Composable
fun StrongLine(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = 28.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)

// ---- Dates and times ----

fun dayOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

fun LocalDate.startMillis(): Long = atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

fun Context.clock(at: Long): String = DateFormat.getTimeFormat(this).format(at)

/** "Today", "Yesterday", then weekdays, then dates. */
fun Context.dayName(day: LocalDate): String {
    val today = LocalDate.now()
    val at = day.startMillis()
    return when {
        day == today -> getString(R.string.today)
        day == today.minusDays(1) -> getString(R.string.yesterday)
        day > today.minusDays(7) -> DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_WEEKDAY)
        day.year == today.year -> DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR)
        else -> DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
    }
}

/** "Today, 9:34 PM" */
fun Context.dayAndClock(at: Long): String = "${dayName(dayOf(at))}, ${clock(at)}"
