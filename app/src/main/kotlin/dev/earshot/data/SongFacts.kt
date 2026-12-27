package dev.earshot.data

/**
 * Fills in what recognition alone does not say: the cover, the album and how long a song lasts. Knowing the length is what
 * lets the phone sleep until the song is over. Not every edition of the app has someone to ask.
 */
fun interface SongFacts {
    /** Completes a song of the history as far as possible and returns it, or null when nobody can be reached. */
    fun complete(song: Song): Song?
}
