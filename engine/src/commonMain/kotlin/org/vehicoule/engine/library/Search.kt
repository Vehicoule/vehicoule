package org.vehicoule.engine.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.fold
import org.vehicoule.engine.items

/**
 * LIFO gate for searches so a newer keystroke never waits for more than the one query already
 * running, while every concurrent search still gets its own answer.
 */
internal class SearchGate {
    private val lock = Mutex()
    private var busy = false
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun <T> run(block: suspend () -> T): T {
        val turn = lock.withLock {
            if (!busy) {
                busy = true
                null
            } else {
                CompletableDeferred<Unit>().also { waiters.addLast(it) }
            }
        }
        if (turn != null) {
            try {
                turn.await()
            } catch (e: CancellationException) {
                val handOff =
                    withContext(NonCancellable) {
                        lock.withLock { if (!waiters.remove(turn)) nextLocked() else null }
                    }
                handOff?.complete(Unit)
                throw e
            }
        }
        try {
            return block()
        } finally {
            val next = withContext(NonCancellable) { lock.withLock { nextLocked() } }
            next?.complete(Unit)
        }
    }

    private fun nextLocked(): CompletableDeferred<Unit>? {
        val next = waiters.removeLastOrNull()
        if (next == null) busy = false
        return next
    }
}

internal fun Tables.searchLibrary(text: String, universe: Universe, limit: Int): List<Item> {
    if (text.isBlank() || limit <= 0) return emptyList()
    val uni = universe.name.lowercase()
    val folded = fold(text)
    val tokens = extractTokens(folded)
    val ids =
        when {
            tokens.isEmpty() -> emptyList()
            tokens.size == 1 -> searchSingleToken(tokens[0], uni, limit)
            else -> searchMultiTokens(tokens, uni, limit)
        }
    val finalIds =
        if (ids.isNotEmpty() || folded.isEmpty()) ids
        else libraryQueries.searchContains(uni, folded, limit.toLong()).executeAsList()
    return items(finalIds.map(::ItemId))
}

private fun Tables.searchSingleToken(token: String, universe: String, limit: Int): List<String> {
    val q = "\"$token\"*"
    val out = ArrayList<String>(limit.coerceAtMost(64))
    out += libraryQueries.searchFts("title : $q", universe, limit.toLong()).executeAsList()
    if (out.size < limit) {
        out +=
            libraryQueries
                .searchFts("creators : $q NOT title : $q", universe, (limit - out.size).toLong())
                .executeAsList()
    }
    if (out.size < limit) {
        out +=
            libraryQueries
                .searchFts(
                    "parent : $q NOT {title creators} : $q",
                    universe,
                    (limit - out.size).toLong(),
                )
                .executeAsList()
    }
    return out
}

private fun Tables.searchMultiTokens(
    tokens: List<String>,
    universe: String,
    limit: Int,
): List<String> {
    val query = tokens.joinToString(" ") { "\"$it\"*" }
    val rows = libraryQueries.searchFtsMulti(query, universe).executeAsList()
    if (rows.isEmpty()) return emptyList()
    return rows
        .map { row ->
            val titleWords = extractTokens(row.sort_title)
            val creatorWords = extractTokens(fold(row.creators))
            val tier =
                when {
                    tokens.all { t -> titleWords.any { it.startsWith(t) } } -> 0
                    tokens.any { t -> titleWords.any { it.startsWith(t) } } -> 1
                    tokens.any { t -> creatorWords.any { it.startsWith(t) } } -> 2
                    else -> 3
                }
            Ranked(row.id, tier, row.liked, row.plays, row.sort_title)
        }
        .sortedWith(
            compareBy({ it.tier }, { !it.liked }, { -it.plays }, { it.sortTitle }, { it.id }),
        )
        .take(limit)
        .map { it.id }
}

private class Ranked(
    val id: String,
    val tier: Int,
    val liked: Boolean,
    val plays: Long,
    val sortTitle: String,
)

/** Splits already-folded text into plain letter/digit tokens so FTS5 syntax is never active. */
private fun extractTokens(folded: String): List<String> {
    val out = ArrayList<String>()
    var start = -1
    for (i in folded.indices) {
        if (folded[i].isLetterOrDigit()) {
            if (start < 0) start = i
        } else if (start >= 0) {
            out += folded.substring(start, i)
            start = -1
        }
    }
    if (start >= 0) out += folded.substring(start)
    return out
}
