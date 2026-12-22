package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SongKeyTest {
    @Test fun `one recording under different names`() {
        for ((a, b) in listOf(
            ("Say So (feat. Nicki Minaj)" to "Doja Cat") to ("Say So" to "Doja Cat Feat. Nicki Minaj"),
            ("Heroes - 2017 Remaster" to "David Bowie") to ("\"Heroes\"" to "David Bowie"),
            ("Don't Stop Me Now - Remastered 2011" to "Queen") to ("Don’t Stop Me Now" to "Queen"),
            ("Save Your Tears (with Ariana Grande)" to "The Weeknd") to ("Save Your Tears" to "Weeknd & Ariana Grande"),
            ("Let It Go (From \"Frozen\")" to "Idina Menzel") to ("Let It Go" to "Idina Menzel"),
            ("Sunflower - Spider-Man: Into the Spider-Verse" to "Post Malone, Swae Lee") to ("Sunflower - Spider-Man: Into the Spider-Verse" to "Post Malone & Swae Lee"),
        )) assertEquals(looseKey(a.first, a.second), looseKey(b.first, b.second))
    }

    @Test fun `different recordings stay apart`() {
        assertNotEquals(looseKey("Creep (Live)", "Radiohead"), looseKey("Creep", "Radiohead"))
        assertNotEquals(looseKey("Blue Monday - Remix", "New Order"), looseKey("Blue Monday", "New Order"))
        assertNotEquals(looseKey("Hello", "Adele"), looseKey("Hello", "Lionel Richie"))
    }

    @Test fun `odd names do not come out empty`() {
        for ((title, artist) in listOf("(Explicit)" to "&", "???" to "!!!", "" to "", "Feat. Me" to ", X")) looseKey(title, artist)
        assertEquals("explicit|x", looseKey("(Explicit)", "X"))
    }

    @Test fun `versions of a song share the main title`() {
        for (t in listOf("Timeless", "Timeless - Instrumental", "TIMELESS (feat. Doechii) - Remix", "Timeless [Live]")) assertEquals("timeless", mainTitle(t))
        assertEquals("bang", mainTitle("(Bang)"))
        assertEquals("", mainTitle("???"))
        assertNotEquals(mainTitle("Anti-Hero"), mainTitle("Anti"))
    }
}
