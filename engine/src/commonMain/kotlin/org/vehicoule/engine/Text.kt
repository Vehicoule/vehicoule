package org.vehicoule.engine

/**
 * Splits accents and other marks from their letters, and turns lookalikes (ﬁ, ２) into the usual
 * form.
 */
internal expect fun decompose(text: String): String

internal expect fun sha256(bytes: ByteArray): ByteArray

internal expect fun deflateRaw(bytes: ByteArray): ByteArray

/** Null when damaged, cut short, or larger than [maxBytes] while inflating. */
internal expect fun inflateRaw(bytes: ByteArray, maxBytes: Int): ByteArray?

internal expect fun gzip(bytes: ByteArray): ByteArray

/** Null when damaged, cut short, or larger than [maxBytes] while inflating. */
internal expect fun gunzip(bytes: ByteArray, maxBytes: Int): ByteArray?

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
