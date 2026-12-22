package dev.earshot

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.earshot.ui.SongGlowApp
import dev.earshot.ui.SongGlowTheme
import dev.earshot.ui.Nav
import dev.earshot.ui.Page
import dev.earshot.ui.Tab

class MainActivity : ComponentActivity() {
    private val nav = Nav()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        if (state != null) nav.restore(state) else follow(intent)
        setContent { SongGlowTheme { SongGlowApp(nav) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    override fun onStart() {
        super.onStart()
        // Coming back from the settings app may have changed what we are allowed to do.
        songGlow.listener.refreshSoon()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        nav.save(out)
    }

    private fun follow(intent: Intent) {
        // Set by the shortcut and the tile. Any app can start this screen, so a search is not something its intent can ask
        // for: that would let others switch on the microphone.
        val search = songGlow.searchWanted
        songGlow.searchWanted = false
        if (!songGlow.prefs.setupDone) return nav.open(Page.Setup)
        when {
            // Or opening the app with "search right away" on.
            search || intent.action == Intent.ACTION_MAIN && songGlow.prefs.searchOnOpen -> {
                nav.show(Tab.LISTEN)
                songGlow.listener.search()
            }
            // Holding the Quick Settings tile.
            intent.action == TileService.ACTION_QS_TILE_PREFERENCES -> nav.show(Tab.HISTORY)
            intent.getStringExtra(EXTRA_PAGE) == PAGE_HISTORY -> nav.show(Tab.HISTORY)
            intent.getStringExtra(EXTRA_PAGE) == PAGE_SONG -> {
                nav.show(Tab.HISTORY)
                nav.open(Page.OneSong(intent.getLongExtra(EXTRA_SONG, 0)))
            }
        }
    }

    companion object {
        const val PAGE_LISTEN = "listen"
        const val PAGE_HISTORY = "history"
        const val PAGE_SONG = "song"
        const val EXTRA_SONG = "song"
        private const val EXTRA_PAGE = "page"

        fun intent(context: Context, page: String): Intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PAGE, page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
