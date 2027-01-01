package org.vehicoule.engine.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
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

internal fun Tables.searchLibrary(
    text: String,
    universe: Universe,
    kinds: Set<Kind>,
    limit: Int,
): List<Item> {
    if (text.isBlank() || limit <= 0) return emptyList()
    val uni = universe.name.lowercase()
    val folded = fold(text)
    val tokens = extractTokens(folded).distinct()
    val asked = kinds.map { it.name.lowercase() }.ifEmpty { listOf(null) }
    val ids = asked.flatMap { kind ->
        (if (tokens.isEmpty()) emptyList() else searchTokens(tokens, uni, kind, limit)).ifEmpty {
            if (folded.isEmpty()) emptyList()
            else
                best(
                    limit,
                    { searchQueries.containsByTitle(uni, kind, folded, it).executeAsList() },
                ) { knownOnly, most ->
                    searchQueries.contains(uni, kind, folded, knownOnly, most).executeAsList()
                }
        }
    }
    return items(ids.map(::ItemId))
}

/** The first [limit] in the order of [ranked], without ranking them all when there are many. */
private fun best(
    limit: Int,
    byTitle: (limit: Long) -> List<String>,
    ranked: (knownOnly: Long, limit: Long) -> List<String>,
): List<String> {
    // Fewer than [limit] known ones may be among these: enough others are left behind them.
    val enough = limit * 2L
    val titles = byTitle(enough)
    if (titles.size < 2) return titles
    if (titles.size < enough) return ranked(0, limit.toLong())
    val known = ranked(1, limit.toLong())
    return (known + titles).distinct().take(limit)
}

private fun Tables.searchTokens(
    tokens: List<String>,
    universe: String,
    kind: String?,
    limit: Int,
): List<String> {
    val terms = tokens.map { "\"$it\"*" }
    val all = terms.joinToString(" ", "(", ")")
    val any = terms.joinToString(" OR ", "(", ")")
    val out = ArrayList<String>(limit.coerceAtMost(64))
    fun tier(query: String) {
        if (out.size < limit)
            out +=
                best(
                    limit - out.size,
                    { searchQueries.ftsByTitle(query, universe, kind, it).executeAsList() },
                ) { knownOnly, most ->
                    searchQueries.fts(query, universe, kind, knownOnly, most).executeAsList()
                }
    }
    tier("title : $all")
    if (terms.size > 1) tier("($all AND title : $any) NOT title : $all")
    tier("($all AND creators : $any) NOT title : $any")
    tier("parent : $all NOT {title creators} : $any")
    return out
}

// Unicode categories match whole code points, including letters outside the BMP.
private val words = Regex("""[\p{L}\p{Nd}]+""")

private fun extractTokens(folded: String): List<String> =
    words.findAll(folded).map { it.value }.toList()
