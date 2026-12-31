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
            else libraryQueries.searchContains(uni, kind, folded, limit.toLong()).executeAsList()
        }
    }
    return items(ids.map(::ItemId))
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
                libraryQueries
                    .searchFts(query, universe, kind, (limit - out.size).toLong())
                    .executeAsList()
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
