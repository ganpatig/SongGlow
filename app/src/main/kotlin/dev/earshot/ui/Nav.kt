package dev.earshot.ui

import android.os.Bundle
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class Tab { LISTEN, HISTORY, FAVORITES }

/** A screen that opens on top of the tabs. */
sealed interface Page {
    data object Setup : Page
    /** Explain what the app is about to ask for, and why. Only in the edition that does so: see AskPage. */
    data object AskToListen : Page
    data object AskToDraw : Page
    data object Settings : Page
    data object Library : Page
    data object Songs : Page
    data object Battery : Page
    data object Privacy : Page
    data object Licences : Page
    data class OneSong(val id: Long) : Page
}

/** Where in the app we are. */
@Stable
class Nav {
    var tab by mutableStateOf(Tab.LISTEN)
    private val stack = mutableStateListOf<Page>()
    val page: Page? get() = stack.lastOrNull()
    val depth: Int get() = stack.size

    fun open(page: Page) { if (stack.lastOrNull() != page) stack += page }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    /** Takes [page] away, wherever it is. */
    fun close(page: Page) { stack.removeAll { it == page } }

    /** Leaves whatever is open and goes to [tab]. */
    fun show(tab: Tab) {
        stack.clear()
        this.tab = tab
    }

    fun save(out: Bundle) {
        out.putString("tab", tab.name)
        out.putStringArrayList("pages", ArrayList(stack.map { if (it is Page.OneSong) "song:${it.id}" else it.toString() }))
    }

    fun restore(from: Bundle) {
        tab = Tab.entries.firstOrNull { it.name == from.getString("tab") } ?: Tab.LISTEN
        stack.clear()
        for (name in from.getStringArrayList("pages").orEmpty()) {
            if (name.startsWith("song:")) stack += Page.OneSong(name.substringAfter(':').toLong())
            else PLAIN.firstOrNull { it.toString() == name }?.let { stack += it }
        }
    }

    private companion object {
        val PLAIN = listOf(Page.Setup, Page.AskToListen, Page.AskToDraw, Page.Settings, Page.Library, Page.Songs, Page.Battery, Page.Privacy, Page.Licences)
    }
}
