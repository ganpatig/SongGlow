package dev.earshot.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test fun `different spellings of one song agree`() {
        val wanted = Names.title("Crazy In Love (feat. JAY-Z)")
        for (s in listOf("Crazy in Love", "Crazy In Love - Remastered 2011", "Crazy in Love [Explicit]", "Crazy in Love feat. Jay Z", "CRAZY IN LOVE (Album Version)", "Crazy in Love (Radio Edit)")) {
            assertEquals(s, wanted, Names.title(s))
        }
        assertEquals(Names.title("Señorita"), Names.title("Senorita"))
        assertEquals(Names.title("Don't Stop Me Now - 2011 Mix"), Names.title("Dont Stop Me Now"))
        assertEquals(Names.title("Tum Hi Ho (From \"Aashiqui 2\")"), Names.title("Tum Hi Ho"))
    }

    @Test fun `other recordings of a song are kept apart`() {
        for (s in listOf("Crazy in Love (Live)", "Crazy in Love - Live at Wembley", "Crazy in Love (Rockwilder Remix)", "Crazy in Love [Instrumental]", "Crazy in Love (Acoustic)", "Crazy in Love, Pt. 2 (Karaoke Version)", "Crazy in Love - En Vivo")) {
            assertNull(s, Names.title(s))
        }
        assertNotEquals(Names.key("Crazy in Love"), Names.key("Crazy in Love (Live)"))
        for (s in listOf("Despacito (Remix)", "Despacito [Remix] (feat. Justin Bieber)", "Despacito (feat. Justin Bieber) - Remix", "Despacito feat. Justin Bieber (Remix)")) assertEquals(s, Names.key("Despacito - Remix"), Names.key(s))
        assertEquals("Live is part of the name itself", Names.key("Live and Let Die"), Names.title("Live and Let Die - Remastered"))
        assertEquals("a title that is all brackets", "4", Names.title("(4)"))
    }

    @Test fun `titles in other scripts survive`() {
        assertEquals("夜に駆ける", Names.title("夜に駆ける"))
        assertEquals(Names.title("Кукушка"), Names.title("КУКУШКА"))
        assertNotEquals(Names.title("노래"), Names.title("사랑"))
    }

    @Test fun `every credited artist counts`() {
        for (c in listOf("Beyoncé feat. JAY-Z", "Beyoncé & Jay-Z", "Jay Z, Beyonce", "BEYONCÉ / JAY-Z", "Beyoncé Featuring Jay-Z")) assertTrue(c, "beyonce" in Names.artists(c) && "jayz" in Names.artists(c))
        assertTrue("beatles" in Names.artists("The Beatles") && "thebeatles" in Names.artists("The Beatles"))
        assertTrue("simongarfunkel" in Names.artists("Simon & Garfunkel"))
    }

    @Test fun `titles are shown the way people know them`() {
        for ((given, shown) in listOf(
            "Let It Be - Remastered 2009" to "Let It Be", "Here Comes The Sun - 2019 Mix" to "Here Comes The Sun", "Tum Hi Ho (From \"Aashiqui 2\")" to "Tum Hi Ho", "Dreams - 2004 Remaster" to "Dreams",
            "Africa (Remastered)" to "Africa", "Despacito - Remix" to "Despacito - Remix", "Stay (with Justin Bieber)" to "Stay (with Justin Bieber)", "Mr. Brightside" to "Mr. Brightside", "Creep - Radio Edit" to "Creep", "(4)" to "(4)",
        )) assertEquals(shown, Names.display(given))
    }
}
