package org.vehicoule.engine

/**
 * Splits accents and other marks from their letters, and turns lookalikes (ﬁ, ２) into the usual
 * form.
 */
internal expect fun decompose(text: String): String

internal expect fun sha256(bytes: ByteArray): ByteArray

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
