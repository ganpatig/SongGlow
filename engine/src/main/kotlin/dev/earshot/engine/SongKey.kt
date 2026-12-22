package dev.earshot.engine

/** The same song from different sources gets the same key. */
fun songKey(title: String, artist: String): String = plain(title) + "|" + plain(artist)

/**
 * What the names of one recording have in common wherever they come from: "Say So (feat. Nicki Minaj)" by Doja Cat and
 * "Say So" by Doja Cat Feat. Nicki Minaj, or "Heroes - 2017 Remaster" and "Heroes". A live take or a remix is something else.
 */
fun looseKey(title: String, artist: String): String {
    val bare = plain(GUEST.replace(ISSUE.replace(title, " "), " ")).ifEmpty { plain(title) }
    return bare + "|" + plain(artist.split(TOGETHER).firstOrNull { it.isNotBlank() } ?: artist).removePrefix("the")
}

/** The title without anything that is added to it: "Timeless" for "Timeless - Instrumental" and "Timeless (feat. Doechii)". */
fun mainTitle(title: String): String = plain(title.split(" - ", "(", "[", limit = 2)[0]).ifEmpty { plain(title) }

private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

private val GUEST = Regex("""[(\[]\s*(?:feat\.?|ft\.?|featuring|with)\s[^)\]]*[)\]]|\s(?:feat\.?|ft\.?|featuring)\s[^(\[]*(?=[(\[]|\s[-–—]\s|$)""", RegexOption.IGNORE_CASE)
private val ISSUE = Regex(
    """(?:[(\[]|\s[-–—]\s)\s*(?:\d{4}\s+)?(?:digital(?:ly)?\s+)?(?:remaster(?:ed)?|from\s[^)\]]+|(?:album|single|original|radio|main|explicit|clean|mono|stereo)\s+(?:version|edit|mix)|bonus track|explicit)(?:\s+(?:version|\d{4}|edition))*\s*(?:[)\]]|$)""",
    RegexOption.IGNORE_CASE,
)
private val TOGETHER = Regex("""\s*(?:,|;|/|&|\s(?:feat\.?|ft\.?|featuring|with|and|x|vs\.?)\s)\s*""", RegexOption.IGNORE_CASE)
