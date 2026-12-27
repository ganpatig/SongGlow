package dev.earshot.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.earshot.R
import dev.earshot.SongGlow
import dev.earshot.music.DeviceMusic
import dev.earshot.songGlow

// What the screens of this edition have that the other one doesn't, and the other way round. Both have the same functions.

/** Asks for the microphone during setup. */
@Composable
fun rememberAskToListen(nav: Nav, onAnswer: () -> Unit): () -> Unit = rememberPermission(Manifest.permission.RECORD_AUDIO) { onAnswer() }

/** Leads to the switch of the accessibility service. */
fun askToDraw(context: Context, nav: Nav) = context.openAccessibility()

/** Here Android's own questions do. */
@Composable
fun AskPage(page: Page, nav: Nav) = Unit

/** Android holds back accessibility for apps that were not installed from a store, and hides the way around it well. */
@Composable
fun AccessHelp() {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(look.back).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.restricted_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.restricted_text), color = look.inkSoft, style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton({ context.openAppInfo() }) { Text(stringResource(R.string.open_app_info)) }
    }
}

@SuppressLint("BatteryLife") // Listening on a schedule is the whole point of this app.
fun Context.askForUnrestricted() = openSettings(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

/** Settings for where songs come from, besides the ones stored on the phone. */
fun moreRecognition(app: SongGlow, visits: Int, change: (() -> Unit) -> Unit): Array<@Composable (Shape) -> Unit> {
    val prefs = app.prefs
    return arrayOf(
        { SwitchRow(it, stringResource(R.string.cloud), stringResource(R.string.cloud_text), prefs.cloud) { on -> change { prefs.cloud = on } } },
        { SwitchRow(it, stringResource(R.string.cloud_mobile), stringResource(R.string.cloud_mobile_text), prefs.cloud && prefs.cloudOnMobile, prefs.cloud) { on -> change { prefs.cloudOnMobile = on } } },
        {
            val context = LocalContext.current
            val allowed = remember(visits) { DeviceMusic.isAllowed(context) }
            SwitchRow(it, stringResource(R.string.device_music), stringResource(R.string.device_music_text), prefs.deviceMusic && allowed) { on ->
                prefs.deviceMusic = on
                if (on && !allowed) context.openSettings(DeviceMusic.permissionScreen(context))
            }
        },
    )
}

/** What this edition may use, besides the microphone and the accessibility service. */
fun moreAllowed(context: Context, visits: Int): Array<@Composable (Shape) -> Unit> = arrayOf(
    {
        val on = remember(visits) { context.isUnrestricted() }
        val needed = remember(visits) { needsUnrestricted || context.songGlow.prefs.heldLately(unrestricted = false) > 0 }
        Allowed(it, R.drawable.ic_battery, R.string.setup_battery, if (needed) R.string.may_use_battery else R.string.may_use_battery_not, on) { if (on) context.openAppInfo() else context.askForUnrestricted() }
    },
    {
        val on = remember(visits) { DeviceMusic.isAllowed(context) }
        Allowed(it, R.drawable.ic_headphones, R.string.device_music, R.string.may_use_songs, on) { context.openSettings(DeviceMusic.permissionScreen(context)) }
    },
)

/** For stores that want one. */
@Composable
fun PolicyLink() = Unit
