package org.vehicoule.engine.online

import org.vehicoule.api.Creator
import org.vehicoule.engine.decompose

/**
 * A title taken apart: its [core], and what is said around it, in brackets or after a dash. What
 * changes nothing, a new master for instance, is gone.
 */
internal class Title(text: String, creators: List<Creator> = emptyList()) {
    val core: String
    val guests = mutableSetOf<String>()
    val guestParts = mutableListOf<String>()
    val withGuests = mutableListOf<String>()
    val versions = mutableSetOf<String>()
    val remixers = mutableListOf<String>()
    val others = mutableListOf<String>()
    val words = mutableListOf<String>()

    init {
        val raw = withoutRepeat(plain(text))
        if (raw.none { it in "([{【「-–—" } && !guestWords.containsMatchIn(raw)) {
            words += words(raw)
            core = words.joinToString(" ")
        } else {
            val creatorNames = creators.flatMapTo(mutableSetOf()) { names(plain(it.name)) }
            val cores = mutableListOf<String>()
            pieces(raw, creators) { text, around ->
                val said = text.split(guestWords, limit = 2)
                if (said.size == 2) guestTail(said[1], isWith = false, creatorNames)
                if (around) around(said[0].trim(), creatorNames)
                else
                    words(said[0]).let {
                        cores += it
                        words += it
                    }
            }
            // "(Untitled)": what is around nothing is the title.
            core = cores.ifEmpty { words }.joinToString(" ")
        }
    }

    private fun guestTail(tail: String, isWith: Boolean, creatorNames: Set<String>) {
        tail.split(',', ';').forEachIndexed { i, raw ->
            val part = raw.trim()
            if (part.isEmpty()) return@forEachIndexed
            val said = normalized(part)
            val isExtra =
                name(part) !in creatorNames &&
                    (isNeutral(said) ||
                        i > 0 && part.startsWith("with ") ||
                        isRecordingQualifier(said) && (i > 0 || said.size > 1))
            if (isExtra) around(part, creatorNames)
            else {
                guests += names(part)
                guestParts += part
                if (isWith) withGuests += part
            }
        }
    }

    private fun around(text: String, creatorNames: Set<String>) {
        if (text.startsWith("with ")) {
            guestTail(text.removePrefix("with "), isWith = true, creatorNames)
            return
        }
        val said = normalized(text)
        val changes = said.filter { it in otherRecording }
        val rest = said.filter { it !in otherRecording && it !in emptyWords }
        when {
            said.isEmpty() -> return
            changes.isNotEmpty() -> {
                versions += changes
                if ("remix" in changes && rest.isNotEmpty()) remixers += rest.joinToString(" ")
                else if (rest.isNotEmpty()) others += rest.joinToString(" ")
            }
            isNeutral(said) -> return
            else -> others += rest.ifEmpty { said }.joinToString(" ")
        }
        words += said
    }
}

/**
 * Each [Title.core] that [title] may have, whoever made it: two titles without one in common are
 * never surely the same. Lets a whole library be sorted out from its titles alone.
 */
internal fun possibleCores(title: String): Set<String> {
    val raw = plain(title)
    val work = withoutRepeat(raw)
    // Let Title strip the creator itself. Parsing the suffix alone can strip a repeated work twice.
    val afterName =
        dashes.find(work)?.let { Title(title, listOf(Creator(work.take(it.range.first)))).core }
    return setOfNotNull(words(raw).joinToString(" "), Title(title).core, afterName)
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
            c == '#' || c == '♯' -> out.append(" sharp ")
            c == '♭' -> out.append(" flat ")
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
    (listOf(plain) + plain.split(collaborators)).mapTo(mutableSetOf(), ::name).apply {
        removeAll(nobody)
    }

/** True when every named collaborator in [plain] appears in [people]. */
internal fun coveredBy(plain: String, people: Set<String>): Boolean {
    val whole = name(plain)
    if (whole in nobody || whole in people) return true
    val parts = plain.split(collaborators).map(::name).filterNot { it in nobody }
    return parts.isNotEmpty() && parts.all { it in people }
}

private fun name(plain: String): String {
    val words = words(plain)
    return words.drop(if (words.size > 1 && words[0] == "the") 1 else 0).joinToString("")
}

private fun normalized(text: String): List<String> =
    words(text)
        .joinToString(" ")
        .replace(speed, "spedup")
        .replace(recorded, "rerecorded")
        .split(' ')
        .filter { it.isNotEmpty() }

private fun isNeutral(said: List<String>): Boolean =
    said.isNotEmpty() &&
        (said.first() == "from" && said.size > 1 || neutral.matches(said.joinToString(" ")))

private fun isRecordingQualifier(said: List<String>): Boolean {
    if (said.isEmpty()) return false
    if (said.first() in speedMarkers) return true
    if (said.first() == "live" && (said.size == 1 || said[1] in livePlaces)) return true
    val head = said.dropLastWhile { it in emptyWords || it == "mix" }
    return head.isNotEmpty() &&
        head.last() in otherRecording &&
        head.getOrNull(head.lastIndex - 1) != "and"
}

private fun isDashQualifier(after: String): Boolean {
    val head = after.takeWhile { it !in "([{【「" }.split(dashes, limit = 2).first().trim()
    if (head.isEmpty() || guestWords.matchAt(head, 0) != null) return true
    val said = normalized(head)
    return isNeutral(said) || isRecordingQualifier(said)
}

private fun pieces(text: String, creators: List<Creator>, accept: (String, Boolean) -> Unit) {
    val piece = StringBuilder()
    var afterDash = false
    var depth = 0
    fun finish() {
        " $piece ".split(dashes).forEachIndexed { i, text ->
            if (depth == 0 && i > 0) afterDash = true
            if (text.isNotBlank()) accept(text.trim(), depth > 0 || afterDash)
        }
        piece.clear()
    }
    var raw = text
    val dash = dashes.find(raw)
    if (dash != null) {
        val prefix = name(raw.take(dash.range.first))
        val after = raw.drop(dash.range.last + 1).trim()
        if (creators.any { prefix in names(plain(it.name)) } && !isDashQualifier(after)) raw = after
    }
    for (c in raw) {
        when (c) {
            in "([{【「" -> {
                if (depth == 0) finish() else piece.append(' ')
                depth++
            }
            in ")]}】」" ->
                if (depth > 0) {
                    if (depth == 1) finish() else piece.append(' ')
                    depth--
                }
            else -> piece.append(c)
        }
    }
    finish()
}

/** "Work : Composer: Work: Movement" says the work twice. */
private fun withoutRepeat(plain: String): String {
    val split = plain.indexOf(" : ")
    if (split < 0) return plain
    val work = plain.take(split)
    val rest = plain.drop(split + 3)
    fun spaced(text: String) = words(text).joinToString(" ", " ", " ")
    return if (spaced(work) in spaced(rest)) rest else plain
}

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

private val guestWords = Regex("(?:^|(?<= ))(?:feat|ft|featuring)(?:\\.| ) ?")
private val collaborators =
    Regex(" [-–—] |[()\\[\\],&/;+]| (?:x|and|et|vs\\.?|with|feat\\.?|ft\\.?|featuring) ")

private val nobody = setOf("", "friends", "various", "variousartists", "unknownartist")

private val speed = Regex("""\bspee?d up\b""")
private val recorded = Regex("""\bre recorded\b""")
private val speedMarkers = setOf("slowed", "spedup")
private val livePlaces = setOf("at", "in", "from", "on")
private val otherRecording =
    ("live remix acoustic instrumental karaoke cover tribute demo spedup slowed edit extended rerecorded")
        .split(' ')
        .toSet()
private val emptyWords = setOf("version", "ver", "the")
private val neutral =
    Regex(
        """(?:(?:19|20)\d\d )?(?:digitally |digital )?remaster(?:ed)?(?: (?:19|20)\d\d)?(?: ver(?:sion)?| edition)?""" +
            """|deluxe(?: edition| ver(?:sion)?)?|(?:explicit|clean|album|single) ver(?:sion)?|explicit|clean""" +
            """|original mix|official (?:music |lyrics? )?(?:audio|video)""",
    )
