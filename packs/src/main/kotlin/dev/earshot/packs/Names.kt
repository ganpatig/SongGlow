package dev.earshot.packs

import java.text.Normalizer

/**
 * Brings the names of a song from different sources to one spelling, so they can be compared.
 * "Beyoncé feat. JAY-Z – Crazy In Love (Remastered)" and "Beyonce, Jay Z – Crazy in Love" are the same song.
 * "Crazy in Love (Live)" is not.
 */
object Names {
    /** Words that mark a different recording. Anything else in brackets, such as "feat. X" or "Remastered", is ignored. */
    private val other = Regex(
        """\b(live|en vivo|ao vivo|en directo|dal vivo|unplugged|session|sessions|concert|remix|rmx|mix|bootleg|mashup|dub|rework|acoustic|acústico|acustico|acoustique|akustik|instrumental|karaoke|demo|cover|tribute|a cappella|acapella|orchestral|piano|reprise|sped up|slowed|nightcore|8d|lofi|lo-fi|lullaby|medley|intro|outro|interlude|skit|commentary|part|pt|ii|iii|iv|vol|chapter|take|alternate|alternative|early|rehearsal|extended|club|version 2|v2)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** Mixes that are simply the song as everyone knows it. */
    private val usual = Regex("""\b(original mix|album mix|main mix|single mix|radio mix|original version|album version|single version|radio edit|radio version|extended play|stereo mix|mono mix|[0-9]{4} mix|remastered mix)\b""", RegexOption.IGNORE_CASE)
    private val brackets = Regex("""[(\[{]([^)\]}]*)[)\]}]""")
    private val dash = Regex("""\s[-–—]\s+(.*)$""")
    private val feat = Regex("""\s+(feat\.?|ft\.?|featuring|con|with|prod\.?|vs\.?)\s+.*$""", RegexOption.IGNORE_CASE)
    /** Guests, wherever they are named. */
    private val guest = Regex("""[(\[]\s*(feat\.?|ft\.?|featuring|with)\s[^)\]]*[)\]]|\s(feat\.?|ft\.?|featuring)\s[^(\[]*(?=[(\[]|\s[-–—]\s|$)""", RegexOption.IGNORE_CASE)
    private val noise = Regex(
        """\s*(?:[(\[]|\s[-–—]\s)\s*(?:\d{4}\s+)?(?:digital(?:ly)?\s+)?(?:remaster(?:ed|izado|isé)?|from\s+["“'].*?["”']|(?:album|single|original|radio|main|explicit|clean|mono|stereo)\s+(?:version|edit|mix)|bonus track|explicit|official\s+\w+|\d{4}\s+(?:mix|version|remaster(?:ed)?|stereo mix|mono mix))(?:\s*(?:version|\d{4}|edition|mix))*\s*(?:[)\]]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val nothing = Regex("""\b(karaoke|white noise|brown noise|pink noise|rain sounds|sleep(ing)? (music|sounds)|sounds for|asmr|meditation music|lullaby renditions|tribute to|made famous by|originally performed|in the style of|workout remix|8d audio|nightcore|sped up version|slowed)\b""", RegexOption.IGNORE_CASE)
    private val marks = Regex("""\p{Mn}+""")
    private val split = Regex("""\s*(?:,|;|/|\\|\||\+|•|·|、|，|&|\s+(?:feat\.?|ft\.?|featuring|with|and|y|e|et|und|x|vs\.?|con|presents|pres\.?)\s+)\s*""", RegexOption.IGNORE_CASE)

    fun plain(s: String): String {
        val n = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFKD), "")
        val b = StringBuilder(n.length)
        for (c in n) if (c.isLetterOrDigit()) b.append(c.lowercaseChar())
        return b.toString()
    }

    /** The bare title, or null if this is a live take, a remix or the like. */
    fun title(s: String): String? = parts(s).let { (bare, extra) -> if (isOther(extra)) null else bare }

    /** What two spellings of the same recording have in common: the bare title, or for a live take or a remix all of it. */
    fun key(s: String): String? = parts(s).let { (bare, extra) -> if (isOther(extra)) plain(guest.replace(s, " ")).ifEmpty { null } else bare }

    private fun isOther(extra: String) = extra.isNotEmpty() && other.containsMatchIn(usual.replace(extra, " "))

    private fun parts(s: String): Pair<String?, String> {
        val extra = StringBuilder()
        var rest = brackets.replace(s) { extra.append(' ').append(it.groupValues[1]); " " }
        dash.find(rest)?.let { extra.append(' ').append(it.groupValues[1]); rest = rest.substring(0, it.range.first) }
        rest = feat.replace(rest, "")
        if (rest.isBlank()) return plain(s).ifEmpty { null } to "" // the whole title is in brackets
        return plain(rest).ifEmpty { null } to extra.toString()
    }

    /** A title as people know it: without "Remastered 2009" and the like, but with guests and what kind of version it is. */
    fun display(s: String): String {
        val short = noise.replace(s, "").trim()
        return short.ifEmpty { s.trim() }
    }

    /** Sounds to sleep by, singing along without the singer: nothing that plays around you. */
    fun isNoSong(s: String) = nothing.containsMatchIn(s)

    /** Everyone a credit may stand for: the whole of it, and each name in it. */
    fun artists(credit: String): Set<String> = (listOf(credit) + credit.split(split)).flatMapTo(LinkedHashSet(), ::spellings)

    /** A name on its own, with and without "The". */
    fun spellings(name: String): List<String> {
        val p = plain(name)
        return if (p.isEmpty()) emptyList() else if (p.startsWith("the") && p.length > 5) listOf(p, p.substring(3)) else listOf(p)
    }
}
