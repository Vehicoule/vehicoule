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

/**
 * Follows the JSON of a backup before it is parsed: what the reader skips or turns into a tree must
 * stay small, however large the file.
 */
internal class JsonBounds {
    private var depth = 0
    private var inString = false
    private var escaped = false
    private var length = 0
    private var values = 0
    private var inItems = false
    private val key = StringBuilder()

    fun feed(bytes: ByteArray, offset: Int, length: Int) {
        for (i in offset until offset + length) feed(bytes[i].toInt().toChar())
    }

    private fun feed(c: Char) {
        if (inString) {
            require(++length <= MAX_STRING_BYTES)
            // A key of the root written in another way would hide what comes after it.
            if (depth == 1) require(c != '\\')
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
                depth == 1 && key.length < 8 -> key.append(c)
            }
            return
        }
        // The items become trees, one at a time. A value costs much more than its text.
        if (inItems && depth > 1 && c in ",[{") require(++values <= MAX_ITEM_VALUES)
        when (c) {
            '"' -> {
                inString = true
                length = 0
                if (depth == 1) key.clear()
            }
            '[',
            '{' -> {
                if (depth == 1) {
                    inItems = key.contentEquals("items")
                    // A number, but it is read as a tree too, and nothing counts its values.
                    require(!key.contentEquals("format"))
                }
                require(++depth <= MAX_DEPTH)
            }
            ']',
            '}' -> {
                require(--depth >= 0)
                if (depth == 2) values = 0
            }
            ',',
            ':',
            ' ',
            '\n' -> length = 0
            // A number is read as a text first, whatever its length.
            else -> require(++length <= MAX_STRING_BYTES)
        }
    }

    private companion object {
        const val MAX_DEPTH = 64
        const val MAX_STRING_BYTES = 1 shl 20
        const val MAX_ITEM_VALUES = 50_000
    }
}
