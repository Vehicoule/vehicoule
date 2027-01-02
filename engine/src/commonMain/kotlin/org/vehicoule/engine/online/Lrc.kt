package org.vehicoule.engine.online

import org.vehicoule.api.Lyrics

private const val MaxBytes = 256 * 1024
private const val MaxLines = 4_096
private const val MaxWords = 65_536
private const val MaxOffsetMs = 3_600_000L

/** `[01:23.45]`, only where it is read: a bracket further in the line belongs to the words. */
private val lineTime = Regex(" *\\[(\\d{1,4}):([0-5]?\\d)(?:\\.(\\d{1,3}))?\\]")
private val wordTime = Regex("<(\\d{1,4}):([0-5]?\\d)(?:\\.(\\d{1,3}))?>")
private val offsetTag = Regex("^\\s*\\[offset: *([+-]?\\d{1,9}) *\\]", RegexOption.IGNORE_CASE)

/** Parses LRC text into timed lines, or returns null when no valid line remains. */
internal fun parseLrc(text: String): Lyrics.Synced? {
    if (text.length > MaxBytes || text.encodeToByteArray().size > MaxBytes) return null
    val source = text.removePrefix("\ufeff").lineSequence()
    val offset =
        source
            .firstNotNullOfOrNull { offsetTag.find(it)?.groupValues?.get(1)?.toLongOrNull() }
            ?.takeIf { it in -MaxOffsetMs..MaxOffsetMs } ?: 0L
    val lines = mutableListOf<Lyrics.Line>()
    var words = 0
    var bytes = 0
    reading@ for (line in source) {
        val times = mutableListOf<Long>()
        var at = 0
        while (true) {
            val time = lineTime.matchAt(line, at) ?: break
            times += time.ms()
            at = time.range.last + 1
        }
        if (times.isEmpty()) continue
        val base = times.min()
        val (said, timed) = timedWords(line.substring(at), base)
        // Repeated timestamps must not expand into megabytes when rendered as plain text.
        val size = said.encodeToByteArray().size + 1
        for (time in times) {
            bytes += size
            words += timed.size
            if (bytes > MaxBytes || lines.size == MaxLines || words > MaxWords) break@reading
            // The words are timed for the earliest place of the line: they move with it.
            val move = time - base - offset
            lines +=
                Lyrics.Line(
                    (time - offset).coerceAtLeast(0),
                    said,
                    timed.map { it.copy(startMs = (it.startMs + move).coerceAtLeast(0)) },
                )
        }
    }
    if (lines.all { it.text.isEmpty() }) return null
    return Lyrics.Synced(lines.sortedBy { it.startMs })
}

/** Every time, [ms] later. */
internal fun Lyrics.Synced.later(ms: Long): Lyrics.Synced {
    if (ms == 0L) return this
    fun Long.moved() = (this + ms).coerceAtLeast(0)
    return Lyrics.Synced(
        lines.map { line ->
            line.copy(
                startMs = line.startMs.moved(),
                words = line.words.map { it.copy(startMs = it.startMs.moved()) },
            )
        },
        laterMs = ms,
    )
}

/** A text file, whatever wrote it. Null for what is not one. */
internal fun readText(file: ByteArray): String? {
    fun starts(vararg bytes: Int) =
        file.size >= bytes.size && bytes.indices.all { file[it] == bytes[it].toByte() }
    fun wide(high: Int) =
        CharArray(file.size / 2 - 1) {
                val at = (it + 1) * 2
                val first = file[at + high].toInt() and 0xff
                (first shl 8 or (file[at + 1 - high].toInt() and 0xff)).toChar()
            }
            .concatToString()
    if (file.size > MaxBytes) return null
    val text =
        when {
            starts(0xff, 0xfe) -> wide(high = 1)
            starts(0xfe, 0xff) -> wide(high = 0)
            else ->
                try {
                    file.decodeToString(throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    // Older than UTF-8: every byte is a letter.
                    CharArray(file.size) { (file[it].toInt() and 0xff).toChar() }.concatToString()
                }
        }
    return text.removePrefix("\ufeff").takeIf { '\u0000' !in it }
}

private val tag = Regex("^\\s*\\[[A-Za-z#]+:[^\\]]*\\]\\s*$")

/** An LRC file says who sings at its top, also when its lines have no times. */
internal fun withoutTags(text: String): String =
    text.lineSequence().filterNot(tag::matches).joinToString("\n").trim()

/** The text without its times, and its words when they have some. */
private fun timedWords(text: String, lineStart: Long): Pair<String, List<Lyrics.Word>> {
    val times = wordTime.findAll(text).toList()
    val after = times.mapIndexedNotNull { i, time ->
        val end = times.getOrNull(i + 1)?.range?.first ?: text.length
        val word = text.substring(time.range.last + 1, end)
        // An empty one only says when the last word ends.
        if (word.isBlank()) null else Lyrics.Word(time.ms(), word)
    }
    val before =
        if (after.isEmpty()) null
        else
            text
                .substring(0, times.first().range.first)
                .trimStart()
                .takeIf { it.isNotBlank() }
                ?.let { Lyrics.Word(lineStart, it) }
    return wordTime.replace(text, "").trim() to (listOfNotNull(before) + after)
}

private fun MatchResult.ms(): Long {
    val (minutes, seconds, fraction) = destructured
    return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fraction.padEnd(3, '0').toLong()
}
