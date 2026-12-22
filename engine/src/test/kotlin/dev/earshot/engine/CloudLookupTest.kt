package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLookupTest {
    private fun reply(pitch: Double, speed: Double) = CloudLookup.parse(
        """{"matches":[{"id":"1","offset":101.99,"frequencyskew":$pitch,"timeskew":$speed}],
            "track":{"key":"40","title":"Harvest Moon","subtitle":"Neil Young"}}"""
    ) as LookupResult.Found

    @Test fun `a song at its normal pitch and speed is certain`() {
        // As answered for songs played into a noisy room.
        for ((pitch, speed) in listOf(0.0003 to -0.003, -0.00056 to 0.0064, 0.00294 to 0.006, 0.0 to 0.0)) {
            val found = reply(pitch, speed)
            assertTrue("$pitch $speed", found.certain)
            assertEquals("Harvest Moon", found.song.title)
            assertEquals(101.99, found.song.offsetSeconds, 0.001)
        }
    }

    @Test fun `a song that had to be bent to fit is not`() {
        // As answered for the hum of a microphone in an empty room.
        for ((pitch, speed) in listOf(0.0241 to 0.0231, 0.0013 to 0.0168, -0.0219 to -0.0162, 0.0403 to 0.0402)) {
            assertFalse("$pitch $speed", reply(pitch, speed).certain)
        }
    }

    @Test fun `no track means no match`() {
        assertEquals(LookupResult.NoMatch, CloudLookup.parse("""{"matches":[],"tagid":"x"}"""))
    }
}
