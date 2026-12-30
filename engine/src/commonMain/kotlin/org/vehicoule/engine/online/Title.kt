package org.vehicoule.engine.online

import org.vehicoule.engine.decompose

/**
 * A title taken apart: its [core], and what is said around it, in brackets or after a dash. What
 * changes nothing, a new master for instance, is gone.
 */
internal class Title(text: String, creators: Set<String> = emptySet()) {
    /** Empty when there is nothing to compare: such a title is like no other. */
    val core: String

    /** "feat.", "ft.", "with": as [names]. */
    val guests = mutableSetOf<String>()

    /** Live, remix...: each makes another recording. */
    val versions = mutableSetOf<String>()

    /** Whose remix it is. */
    val remixers = mutableSetOf<String>()

    /** What else is said, piece by piece. Nobody knows here what it changes. */
    val others = mutableSetOf<String>()

    /** All of it but the guests and what changes nothing, however it was written. */
    val words = mutableListOf<String>()

    init {
        val cores = mutableListOf<String>()
        for (piece in pieces(plain(text), creators)) {
            val said = piece.text.split(guestWords, limit = 2)
            if (said.size == 2) guests += names(said[1])
            if (piece.isAround) around(said[0].trim())
            else
                words(said[0]).let {
                    cores += it
                    words += it
                }
        }
        // "(Untitled)": what is around nothing is the title.
        core = cores.ifEmpty { words }.joinToString(" ")
    }

    private fun around(text: String) {
        if (text.startsWith("with ")) {
            guests += names(text.removePrefix("with "))
            return
        }
        val said =
            sameWords
                .fold(" ${words(text).joinToString(" ")} ") { all, (from, to) ->
                    all.replace(" $from ", " $to ")
                }
                .trim()
                .split(' ')
        val changes = said.filter { it in otherRecording }
        val rest = said.filter { it !in otherRecording && it !in emptyWords }
        when {
            said == listOf("") -> return
            changes.isNotEmpty() -> {
                versions += changes
                if ("remix" in changes) remixers += rest
                else if (rest.isNotEmpty()) others += rest.joinToString(" ")
            }
            said.first() == "from" || changesNothing(said) -> return
            else -> others += rest.ifEmpty { said }.joinToString(" ")
        }
        words += said
    }
}

/** Lower case, without accents, single spaces. */
internal fun plain(text: String): String =
    decompose(text).filterNot(::isOptional).lowercase().replace(spaces, " ").trim()

/**
 * Letters and digits of every script, with the marks that make another letter of them: only accents
 * and the vowel points that people leave out are gone.
 */
internal fun words(plain: String): List<String> {
    val out = StringBuilder(plain.length)
    var isPicture = false
    for (c in plain) {
        if (c.isHighSurrogate()) isPicture = c in pictures
        when {
            c in apostrophes || c.category == CharCategory.FORMAT -> Unit
            c == '&' -> out.append(" and ")
            c.isSurrogate() -> out.append(if (isPicture) ' ' else c)
            c.isLetterOrDigit() || c.category in letterMarks -> out.append(c)
            else -> out.append(' ')
        }
    }
    return out.split(' ').filter { it.isNotEmpty() }
}

/**
 * Everybody in a name that may hold several, ready to compare. The whole name is there too, for
 * those that are written with a comma or an ampersand.
 */
internal fun names(plain: String): Set<String> =
    (listOf(plain) + plain.split(collaborators) + plain.split(otherSpelling))
        .mapTo(mutableSetOf(), ::name)
        .apply { removeAll(nobody) }

private fun name(plain: String): String {
    val words = words(plain)
    return words.drop(if (words.size > 1 && words[0] == "the") 1 else 0).joinToString("")
}

private class Piece(val text: String, val isAround: Boolean)

private fun pieces(plain: String, creators: Set<String>): List<Piece> {
    val outside = StringBuilder()
    val out = mutableListOf<Piece>()
    var isAfterDash = false
    fun endOutside() {
        " $outside ".split(dashes).forEachIndexed { i, text ->
            if (i > 0) isAfterDash = true
            if (text.isNotBlank()) out += Piece(text, isAfterDash)
        }
        outside.clear()
    }
    val inside = StringBuilder()
    var depth = 0
    for (c in withoutRepeat(plain)) {
        when (c) {
            in "([{【「" -> {
                if (depth++ == 0) endOutside() else inside.append(' ')
            }
            in ")]}】」" ->
                if (depth > 0 && --depth == 0) {
                    out += Piece(inside.toString(), isAround = true)
                    inside.clear()
                } else if (depth > 0) inside.append(' ')
            else -> (if (depth > 0) inside else outside).append(c)
        }
    }
    if (depth > 0) out += Piece(inside.toString(), isAround = true)
    endOutside()
    // "Somebody - Title".
    val first = out.firstOrNull() ?: return out
    val second = out.getOrNull(1) ?: return out
    if (first.isAround || name(first.text) !in creators) return out
    return listOf(Piece(second.text, isAround = false)) + out.drop(2)
}

/** "Work : Composer: Work: Movement" says the work twice. */
private fun withoutRepeat(plain: String): String {
    val (work, rest) = plain.split(" : ", limit = 2).takeIf { it.size == 2 } ?: return plain
    fun spaced(text: String) = words(text).joinToString(" ", " ", " ")
    return if (spaced(work) in spaced(rest)) rest else plain
}

private fun changesNothing(said: List<String>) =
    neutral.any { said.containsAll(it) } && said.all { it in besideNeutral || year.matches(it) }

private fun isOptional(c: Char) =
    c in '\u0300'..'\u036f' || // accents
        c in '\u0591'..'\u05c7' ||
        c in '\u064b'..'\u065f' ||
        c == '\u0670' ||
        c in '\ufe00'..'\ufe0f'

private val spaces = Regex("\\s+")
private val letterMarks = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)
private const val apostrophes = "'’‘`´ʼ"

/** The first half of an emoji. The other letters that take two are kept. */
private val pictures = '\ud83c'..'\ud83e'
private val dashes = Regex(" [-–—](?= )")
private val year = Regex("(19|20)\\d\\d")

private val guestWords = Regex("(?:^|(?<= ))(?:feat|ft|featuring)(?:\\.| ) ?")
private val collaborators =
    Regex(" ?[,&/;+] ?| (?:x|and|et|vs\\.?|with|feat\\.?|ft\\.?|featuring) ")

/** One name in two scripts. */
private val otherSpelling = Regex(" [-–—] |[()\\[\\]]")
private val nobody = setOf("", "friends", "various", "variousartists", "unknownartist")

private val sameWords =
    listOf(
        "sped up" to "spedup",
        "speed up" to "spedup",
        "re recorded" to "rerecorded",
        "ver" to "version",
    )
private val otherRecording =
    setOf(
        "live",
        "remix",
        "acoustic",
        "instrumental",
        "karaoke",
        "cover",
        "tribute",
        "demo",
        "spedup",
        "slowed",
        "edit",
        "extended",
        "rerecorded",
    )
private val emptyWords = setOf("version", "the")
private val neutral =
    listOf(
        setOf("remaster"),
        setOf("remastered"),
        setOf("deluxe"),
        setOf("explicit"),
        setOf("clean"),
        setOf("album", "version"),
        setOf("single", "version"),
        setOf("original", "mix"),
        setOf("official", "audio"),
        setOf("official", "video"),
    )
private val besideNeutral =
    neutral.flatten().toSet() +
        setOf("edition", "digital", "digitally", "music", "lyric", "lyrics", "the", "in", "hd")
