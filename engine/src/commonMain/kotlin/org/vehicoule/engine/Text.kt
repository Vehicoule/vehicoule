package org.vehicoule.engine

import org.vehicoule.engine.backup.BackupSnapshot

/**
 * Splits accents and other marks from their letters, and turns lookalikes (ﬁ, ２) into the usual
 * form.
 */
internal expect fun decompose(text: String): String

internal expect fun sha256(bytes: ByteArray): ByteArray

internal expect fun deflateRaw(bytes: ByteArray): ByteArray

/** Null when damaged, cut short, or larger than [maxBytes] while inflating. */
internal expect fun inflateRaw(bytes: ByteArray, maxBytes: Int): ByteArray?

internal expect fun gzip(snapshot: BackupSnapshot): ByteArray

/** The reader enforces [maxBytes] on the uncompressed data. */
internal expect fun gunzip(bytes: ByteArray, maxBytes: Int): BackupSnapshot?

/** To sort and compare: lower case, no accents, single spaces. Letters of every script stay. */
internal fun fold(text: String): String =
    decompose(text).filterNot { it.category in marks }.lowercase().trim().replace(spaces, " ")

private val marks =
    setOf(
        CharCategory.NON_SPACING_MARK,
        CharCategory.ENCLOSING_MARK,
        CharCategory.COMBINING_SPACING_MARK,
    )
private val spaces = Regex("\\s+")

/** Tracks JSON nesting depth on raw UTF-8 bytes so skipped unknown fields stay bounded. */
internal class JsonDepth(private val max: Int = 64) {
    private var depth = 0
    private var inString = false
    private var escaped = false

    fun feed(bytes: ByteArray, offset: Int, length: Int) {
        for (i in offset until offset + length) {
            when (val b = bytes[i].toInt()) {
                '"'.code -> {
                    if (inString) {
                        if (escaped) escaped = false else inString = false
                    } else {
                        inString = true
                    }
                }
                '\\'.code -> if (inString) escaped = !escaped
                else -> {
                    if (inString) {
                        escaped = false
                    } else if (b == '['.code || b == '{'.code) {
                        depth++
                        require(depth <= max)
                    } else if (b == ']'.code || b == '}'.code) {
                        depth--
                        require(depth >= 0)
                    }
                }
            }
        }
    }
}
