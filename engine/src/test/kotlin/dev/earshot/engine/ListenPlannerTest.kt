package dev.earshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ListenPlannerTest {
    private val minute = 60_000L

    @Test
    fun quietRoomsAreCheckedLessAndLess() {
        val p = ListenPlanner()
        var now = 0L
        val gaps = List(70) { p.after(Heard.Quiet, now, night = true).also { now += it } }
        assertEquals(minute, gaps.first())
        assertEquals(5 * minute, gaps.last())
        assertEquals(gaps.sorted(), gaps)
        assertEquals("by day music may start any moment", 2 * minute, p.after(Heard.Quiet, now))
        p.somewhereNew()
        assertEquals(minute, p.after(Heard.Quiet, now))
    }

    @Test
    fun aNamedSongIsLeftAloneUntilItEnds() {
        val p = ListenPlanner()
        assertEquals(186_000, p.after(Heard.Song(180_000, same = false), 0))
        assertFalse("a glance straight away needs no recheck", p.wantsCheckNow(20_000, looking = true))
        assertTrue("a glance a while later does", p.wantsCheckNow(70_000, looking = true))
        assertFalse("merely moving does not", p.wantsCheckNow(70_000, looking = false))
    }

    @Test
    fun skippingIsNoticedAndForgotten() {
        val p = ListenPlanner()
        var now = 0L
        repeat(4) { p.after(Heard.Song(200_000, same = false), now); now += 40_000 }
        assertEquals("songs keep being skipped, so check mid-song", 75_000, p.after(Heard.Song(200_000, same = false), now))
        repeat(8) { now += 206_000; p.after(Heard.Song(200_000, same = false), now) }
        assertEquals("songs now play to the end", 206_000, p.after(Heard.Song(200_000, same = false), now + 206_000))
    }

    @Test
    fun theGapBetweenSongsDoesNotCostAMinute() {
        val p = ListenPlanner()
        p.after(Heard.Song(60_000, same = false), 0)
        assertEquals(12_000, p.after(Heard.Sound, 66_000))
        assertEquals(25_000, p.after(Heard.Quiet, 80_000))
        assertEquals("the music really has stopped", minute, p.after(Heard.Quiet, 110_000))
    }

    @Test
    fun unknownMusicIsRetriedSoonThenLeftAlone() {
        val p = ListenPlanner()
        val gaps = List(6) { p.after(Heard.UnknownMusic, 0) }
        assertTrue(gaps.first() < 15_000)
        assertEquals(gaps.sorted(), gaps)
        assertEquals(240_000, gaps.last())
    }

    /**
     * Lives through a believable day and adds up the microphone time. The app's promise of "very low
     * battery" rests on this number staying small.
     */
    @Test
    fun aWholeDayNeedsOnlyMinutesOfMicrophone() {
        for (pace in Pace.entries) {
            val day = simulate(pace)
            println(day)
            if (pace == Pace.BALANCED) {
                assertTrue("mic ${day.micSeconds} s", day.micSeconds < 40 * 60)
                assertTrue("found ${day.named} of ${day.songs}", day.named >= day.songs * 0.85)
                assertTrue("typical wait ${day.typicalWait} s", day.typicalWait < 45)
            }
        }
    }

    data class Day(val pace: Pace, val checks: Int, val micSeconds: Double, val lookups: Int, val songs: Int, val named: Int, val typicalWait: Long, val waitAfterSilence: Long)

    private fun simulate(pace: Pace): Day {
        val random = Random(7)
        /** [over] is when it would end if nobody skipped it. */
        data class Song(val start: Long, val end: Long, val over: Long)
        val hour = 60 * minute
        val songs = ArrayList<Song>()
        fun playlist(from: Long, to: Long, skipping: Float = 0f) {
            var t = from
            while (t < to) {
                val length = 150_000L + random.nextLong(120_000)
                val heard = if (random.nextFloat() < skipping) 20_000 + random.nextLong(70_000) else length
                songs += Song(t, t + heard, t + length)
                t += heard + 1500
            }
        }
        playlist(8 * hour + 20 * minute, 8 * hour + 50 * minute) // car radio
        playlist(12 * hour, 13 * hour)                           // café
        playlist(18 * hour, 21 * hour, skipping = 0.25f)         // music at home, skipping now and then
        playlist(22 * hour + 20 * minute, 22 * hour + 50 * minute) // put on after an hour of reading in silence
        fun noisy(t: Long) = t in (7 * hour)..(21 * hour)

        val p = ListenPlanner(pace)
        var now = 0L
        var checks = 0; var mic = 0.0; var lookups = 0
        var showing = -1
        val named = HashMap<Int, Long>()
        while (now < 24 * hour) {
            checks++
            var took = 2000L
            val i = songs.indexOfFirst { now in it.start until it.end - 8000 }
            val heard = if (i >= 0) {
                if (random.nextFloat() < 0.85f) {
                    mic += 6.5; lookups++; took = 7000
                    val same = i == showing
                    showing = i
                    named.putIfAbsent(i, now + 7000 - songs[i].start)
                    Heard.Song(songs[i].over - now - 7000, same)
                } else { mic += 11.5; lookups += 2; took = 12_000; Heard.UnknownMusic }
            } else if (noisy(now)) { mic += 1.2; Heard.Sound } else { mic += 0.5; Heard.Quiet }
            now += took
            now += p.after(heard, now, night = now < 7 * hour || now >= 23 * hour)
            if (noisy(now) && random.nextInt(25) == 0) p.somewhereNew()
        }
        val waits = named.values.sorted()
        val silence = songs.indexOfFirst { it.start >= 22 * hour }
        return Day(pace, checks, mic, lookups, songs.size, named.size, waits[waits.size / 2] / 1000, (named[silence] ?: -1000) / 1000)
    }
}
