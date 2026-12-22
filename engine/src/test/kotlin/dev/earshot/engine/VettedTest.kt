package dev.earshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class VettedTest {
    @Test fun `real addresses pass unchanged`() {
        for (a in listOf(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/ab/cd/source/400x400bb.jpg", "https://i.scdn.co/image/ab67616d0000b273",
        )) assertEquals(a, Vetted.cover(a))
        val preview = "https://audio-ssl.itunes.apple.com/itunes-assets/AudioPreview115/v4/a/mzaf_1.plus.aac.p.m4a"
        assertEquals(preview, Vetted.preview(preview))
        for (a in listOf("https://github.com/a/b/releases/download/songs/US-20261222.pack", "https://release-assets.githubusercontent.com/x?sp=r&sig=" + "a".repeat(1500))) assertEquals(a, Vetted.download(a))
        for (a in listOf("https://www.shazam.com/track/40/harvest-moon", "https://music.apple.com/us/song/1")) assertEquals(a, Vetted.page(a))
    }

    @Test fun `anything else is dropped`() {
        for (a in listOf(
            "http://www.shazam.com/track/40", "https://evil.example/shazam.com", "https://shazam.com.evil.example/", "https://notshazam.com/",
            "https://www.shazam.com@evil.example/", "https://user:pw@www.shazam.com/", "https://www.shazam.com:8443/", "tel:+15551234", "sms:+15551234",
            "intent://x#Intent;scheme=https;end", "javascript:alert(1)", "file:///data/data/dev.earshot/databases/history.db", "content://sms/inbox",
            "market://details?id=x", "//www.shazam.com/", "https:///track", "https://www.shazam.com\\@evil.example/", "not an address", "", "https://www.shazam.com/" + "a".repeat(2000),
        )) {
            assertNull(a, Vetted.page(a)); assertNull(a, Vetted.cover(a)); assertNull(a, Vetted.preview(a)); assertNull(a, Vetted.download(a))
        }
        assertNull(Vetted.page(null))
    }

    @Test fun `ids are numbers`() {
        assertEquals("1440935467", Vetted.id("1440935467"))
        for (bad in listOf("", "12a", "../../x", "1&id=2", "１２３", "1".repeat(21), null)) assertNull(bad, Vetted.id(bad))
    }

    @Test fun `texts and downloads have a size`() {
        assertEquals("Dreams", Vetted.text("  Dreams "))
        assertNull(Vetted.text("   "))
        assertEquals(300, Vetted.text("x".repeat(100_000))!!.length)
        assertArrayEquals(ByteArray(10), Vetted.read(ByteArray(10).inputStream(), 10))
        assertThrows(IOException::class.java) { Vetted.read(ByteArray(11).inputStream(), 10) }
    }

    @Test fun `a poisoned reply loses its poison and keeps its song`() {
        val found = CloudLookup.parse(
            """{"matches":[{"id":"1","offset":-1e12}],"track":{"key":"40","title":"Harvest Moon","subtitle":"Neil Young",
                "url":"tel:+15551234","share":{"href":"https://evil.example/track"},"images":{"coverart":"file:///data/data/dev.earshot/databases/history.db"},
                "hub":{"actions":[{"type":"applemusicplay","id":"../../evil"},{"type":"uri","uri":"https://evil.example/a.m4a"}]}}}"""
        ) as LookupResult.Found
        assertEquals("Harvest Moon", found.song.title)
        assertNull(found.song.shareUrl); assertNull(found.song.artworkUrl); assertNull(found.song.previewUrl); assertNull(found.song.appleId)
        assertEquals(0.0, found.song.offsetSeconds, 0.0)
    }
}
