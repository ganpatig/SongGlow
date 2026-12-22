package dev.earshot.engine

/** How often to listen. The figures are the starting gap; quiet places stretch it. */
enum class Pace(val baseMs: Long) {
    SAVER(120_000),
    BALANCED(60_000),
    QUICK(30_000);

    /** One step quicker, for when the phone is plugged in and the battery is no concern. */
    val quicker: Pace get() = entries[minOf(ordinal + 1, entries.lastIndex)]
}

/** What one round of listening came to. */
sealed interface Heard {
    /** Too quiet for music to be playing nearby. */
    data object Quiet : Heard
    /** Sound, but not music. */
    data object Sound : Heard
    /** Music that could not be named. */
    data object UnknownMusic : Heard
    /** Music, but there was no connection to look it up with. */
    data object MusicOffline : Heard
    /**
     * A named song.
     * @property remainingMs how long it should keep playing, or null if its length is unknown
     * @property same true when it is the song that was already showing
     */
    data class Song(val remainingMs: Long?, val same: Boolean) : Heard
}

/**
 * Decides when to listen next. This is where the battery is won: a check costs about a second of
 * microphone time, so the aim is to make as few as possible without feeling late.
 *
 *  - Quiet rooms and dull noise stretch the gap: gently by day, because someone may be about to put music
 *    on, and up to five minutes at night.
 *  - Once a song is named its end is known, so nothing is checked until it should be over.
 *  - Places where songs get skipped are noticed, and only those get mid-song checks. Checking every song
 *    half way would cost 40 % more and name hardly any more songs.
 *  - Moving somewhere new, or looking at the phone, snaps straight back to the normal pace.
 *
 * Pure logic with the clock passed in, so a whole day can be simulated in a test.
 */
class ListenPlanner(var pace: Pace = Pace.BALANCED) {
    private var quietRun = 0
    private var soundRun = 0
    private var unknownRun = 0
    /** Checks since music was last heard, or past the end of [GAP] when there was none. */
    private var sinceMusic = GAP.size
    private var songEndsAt = 0L
    private var lastListenAt = NEVER

    /** Running estimate of how often a song is cut short here, 0..1. */
    var skipRate = 0.2f
        private set

    /** Takes in the result of a round that finished at [now] and returns how long to wait for the next. */
    fun after(heard: Heard, now: Long, night: Boolean = false): Long {
        lastListenAt = now
        return when (heard) {
            Heard.Quiet -> {
                noMusic(now)
                soundRun = 0
                betweenSongs() ?: stretch(quietRun++, QUIET_STEPS, if (night) QUIET_NIGHT else QUIET_DAY)
            }

            Heard.Sound -> {
                noMusic(now)
                quietRun = 0
                betweenSongs() ?: stretch(soundRun++, SOUND_STEPS, SOUND_MAX)
            }

            Heard.UnknownMusic, Heard.MusicOffline -> {
                quietRun = 0; soundRun = 0; songEndsAt = 0; sinceMusic = 0
                // Try again soon: a chorus is easier to place than a talk-over intro. Then ease off, as
                // live music and mixes will never match.
                RETRY[unknownRun++.coerceAtMost(RETRY.size - 1)].coerceAtLeast(if (pace == Pace.SAVER) 45_000 else 0)
            }

            is Heard.Song -> {
                quietRun = 0; soundRun = 0; unknownRun = 0; sinceMusic = 0
                if (!heard.same) noteChange(now)
                val left = (heard.remainingMs ?: DEFAULT_REMAINING).coerceIn(0, LONGEST_SONG)
                songEndsAt = now + left
                val untilNext = left + SETTLE
                val check = if (skipRate > SKIPPY) SKIP_CHECK.coerceAtLeast(pace.baseMs) else Long.MAX_VALUE
                minOf(untilNext, check).coerceAtLeast(SOONEST)
            }
        }
    }

    /**
     * Whether something just happened that makes an early check worthwhile.
     * @param looking the person is looking at the phone, rather than it only having moved
     */
    fun wantsCheckNow(now: Long, looking: Boolean): Boolean {
        val since = now - lastListenAt
        return when {
            lastListenAt == NEVER -> true
            // A song is showing and should still be on. Confirm it if it has been a while.
            now < songEndsAt -> looking && since > LOOK_RECHECK
            looking -> since > LOOK_GAP
            else -> since > pace.baseMs
        }
    }

    /** The phone moved, or woke: whatever was learned about this spot being quiet no longer holds. */
    fun somewhereNew() {
        quietRun = 0
        soundRun = 0
    }

    fun expectedSongEnd(): Long = songEndsAt

    /** Music stopped a moment ago, so the next song is probably about to start: look again soon. */
    private fun betweenSongs(): Long? =
        if (sinceMusic < GAP.size) GAP[sinceMusic++].coerceAtMost(pace.baseMs) else null

    private fun stretch(run: Int, steps: IntArray, max: Float): Long {
        val stage = steps.count { run >= it }
        val factor = 1f + (max - 1f) * stage / steps.size
        return (pace.baseMs * factor).toLong().coerceAtMost(LONGEST_GAP)
    }

    private fun noMusic(now: Long) {
        if (songEndsAt - now > EARLY) learn(1f)
        songEndsAt = 0
        unknownRun = 0
    }

    private fun noteChange(now: Long) {
        if (songEndsAt == 0L) return
        learn(if (songEndsAt - now > EARLY) 1f else 0f)
    }

    private fun learn(skipped: Float) {
        skipRate += (skipped - skipRate) * 0.25f
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE / 2
        private const val DEFAULT_REMAINING = 120_000L
        private const val LONGEST_SONG = 600_000L
        private const val LONGEST_GAP = 300_000L
        /** Time for the next song to get past its first seconds. */
        private const val SETTLE = 6_000L
        private const val SOONEST = 10_000L
        private const val SKIPPY = 0.35f
        private const val SKIP_CHECK = 75_000L
        private const val EARLY = 20_000L
        private const val LOOK_GAP = 20_000L
        private const val LOOK_RECHECK = 60_000L
        private val GAP = longArrayOf(12_000, 25_000)
        private val RETRY = longArrayOf(12_000, 25_000, 60_000, 120_000, 240_000)
        private val QUIET_STEPS = intArrayOf(5, 15, 30, 60)
        private const val QUIET_DAY = 2f
        private const val QUIET_NIGHT = 5f
        private val SOUND_STEPS = intArrayOf(4, 10, 20)
        private const val SOUND_MAX = 2f
    }
}
