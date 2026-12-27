package dev.earshot.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.earshot.Edition
import dev.earshot.R
import dev.earshot.SongGlow
import dev.earshot.listen.Resting
import dev.earshot.songGlow

// What the screens of this edition have that the other one doesn't, and the other way round. Both have the same functions.

/** Explains listening in the background, and asks for it and for the microphone. */
@Composable
fun rememberAskToListen(nav: Nav, onAnswer: () -> Unit): () -> Unit = { nav.open(Page.AskToListen) }

/** Explains the accessibility service, and leads to its switch. */
fun askToDraw(context: Context, nav: Nav) = nav.open(Page.AskToDraw)

/**
 * Says what SongGlow is about to get access to, what for, and what happens with it. Only the button that says so counts as a
 * yes: going back, or leaving the app, does not. Android asks after that, and nothing starts before both have been answered.
 */
@Composable
fun AskPage(page: Page, nav: Nav) {
    val context = LocalContext.current
    val app = context.songGlow
    if (page == Page.AskToListen) {
        val ask = rememberPermission(Manifest.permission.RECORD_AUDIO) { app.refresh(); nav.close(page) }
        Explanation(
            R.drawable.ic_mic, R.string.ask_listen, R.string.ask_listen_what,
            listOf(
                R.drawable.ic_clock to R.string.ask_listen_when, R.drawable.ic_shield to R.string.ask_listen_sound,
                R.drawable.ic_history to R.string.ask_listen_kept, R.drawable.ic_settings to R.string.ask_listen_stop,
            ),
            onNo = { app.prefs.agreedToListen = false; app.refresh(); nav.close(page) },
            onYes = { app.prefs.agreedToListen = true; app.prefs.enabled = true; ask() },
        )
    } else Explanation(
        R.drawable.ic_lock, R.string.ask_draw, R.string.ask_draw_what,
        listOf(
            R.drawable.ic_open to R.string.ask_draw_data, R.drawable.ic_shield to R.string.ask_draw_not,
            R.drawable.ic_settings to R.string.ask_draw_next, R.drawable.ic_heart to R.string.ask_draw_optional,
        ),
        onNo = { app.prefs.agreedToDraw = false; nav.close(page) },
        onYes = { app.prefs.agreedToDraw = true; nav.close(page); context.openAccessibility() },
    )
}

@Composable
private fun Explanation(icon: Int, title: Int, what: Int, points: List<Pair<Int, Int>>, onNo: () -> Unit, onYes: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(navigationBar())) {
        // Kept short enough to fit on the screen of an ordinary phone, so that all of it is seen before the answer.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 20.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) { Glyph(icon, null, Modifier.size(26.dp), look.onAccent) }
                Text(stringResource(title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
            }
            Surface(Modifier.fillMaxWidth().padding(top = 18.dp), shape = RoundedCornerShape(24.dp), color = look.cardHigh) {
                Text(stringResource(what), Modifier.padding(18.dp), style = MaterialTheme.typography.titleMedium)
            }
            Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                for ((mark, text) in points) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Glyph(mark, null, tint = look.accent)
                    Text(stringResource(text), color = look.ink, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onNo, Modifier.weight(1f).heightIn(min = 56.dp)) { Text(stringResource(R.string.ask_no), style = MaterialTheme.typography.titleMedium) }
            Button(onYes, Modifier.weight(1f).heightIn(min = 56.dp)) { Text(stringResource(R.string.ask_yes), style = MaterialTheme.typography.titleMedium) }
        }
    }
}

/** Apps from a store are not held back. */
@Composable
fun AccessHelp() = Unit

/** Only leads to where the person can set it. */
fun Context.askForUnrestricted() = openAppInfo()

/** All songs come from the phone. */
fun moreRecognition(app: SongGlow, visits: Int, change: (() -> Unit) -> Unit): Array<@Composable (Shape) -> Unit> = emptyArray()

/** What this edition may use, besides the microphone and the accessibility service. */
fun moreAllowed(context: Context, visits: Int): Array<@Composable (Shape) -> Unit> = arrayOf({
    val app = context.songGlow
    val resting by app.listener.resting.collectAsStateWithLifecycle()
    Allowed(it, R.drawable.ic_wave, R.string.may_use_background, R.string.may_use_background_text, resting != Resting.SWITCHED_OFF && app.listener.attached) { context.openAppInfo() }
})

@Composable
fun PolicyLink() {
    val context = LocalContext.current
    Group(null, {
        SettingRow(it, stringResource(R.string.policy), stringResource(R.string.policy_text), R.drawable.ic_shield, onClick = { context.openSettings(Intent(Intent.ACTION_VIEW, Uri.parse(Edition.PRIVACY_POLICY))) }) {
            Glyph(R.drawable.ic_open, null, tint = look.inkSoft)
        }
    })
}
