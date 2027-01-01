package org.vehicoule.app.browse

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

/** What the library has for some [words]. */
internal class Mine(val words: String, val items: List<Item>)

/**
 * One search: the library answers as one types, the sources once they are [asked]. What they
 * answered stays while the page is under another one.
 */
@Stable
internal class Search(
    private val library: Library,
    private val online: Online,
    val universe: Universe,
    private val scope: CoroutineScope,
    words: String = "",
    asked: String? = null,
) : Coming {
    val field = TextFieldState(words)

    val words
        get() = field.text.toString().trim()

    /** Read by the whole page: it changes with the first letter, not with each one. */
    val empty by derivedStateOf { this.words.isEmpty() }

    /** The words the sources were asked for. Null as soon as they change. */
    var asked by mutableStateOf(asked)
        private set

    /** Only this one is shown. Null is everything. */
    var kind by mutableStateOf<Kind?>(null)
        private set

    private var mine by mutableStateOf<Mine?>(null)
    private val answers = mutableStateMapOf<Kind?, Found>()
    private val jobs = mutableMapOf<Kind?, Job>()
    private var turn by mutableIntStateOf(0)

    override var stopped by mutableStateOf<Problem?>(null)
        private set

    private val answer
        get() = answers[kind]

    override val loading
        get() = answer?.loading == true

    override val problems
        get() = answer?.problems.orEmpty()

    override val next
        get() = answer?.list?.next

    /** What the library has. Null until it has answered once. */
    val yours: List<Item>?
        get() = mine?.items?.ofKind()

    /** Whether [yours] answers what is written now, and not a word less. */
    val upToDate
        get() = mine?.words == words

    /** What the sources found. Until they answer for one kind, those of it already there. */
    val theirs: List<Item>
        get() {
            val own = answer?.list?.items.orEmpty()
            val all = answers[null]?.list?.items.orEmpty().ofKind()
            return if (loading && own.size < all.size) all else own
        }

    private fun List<Item>.ofKind() = if (kind == null) this else filter { it.kind == kind }

    /** Looks in the library each time the words change, for as long as the page is there. */
    suspend fun follow() = snapshotFlow {
        words to turn
    }
        .collectLatest { (it, _) ->
            // The one before took its time to stop: what is written is already something else.
            if (it != words) return@collectLatest
            if (it != asked) forget() else if (answers.isEmpty()) ask()
            // A search that starts stops the one before: a late answer never comes here.
            mine = Mine(it, if (it.isEmpty()) emptyList() else library.search(it, universe))
        }

    fun submit() {
        val words = words
        if (words.isEmpty() || words == asked) return
        forget()
        asked = words
        ask()
    }

    fun choose(kind: Kind?) {
        this.kind = kind
        stopped = null
        if (kind !in answers) ask()
    }

    /** The sources are not the same any more: they are asked again once the page is there. */
    fun turn() {
        close()
        answers.clear()
        stopped = null
        turn++
    }

    /** No page shows it any more. */
    fun close() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }

    private fun forget() {
        close()
        answers.clear()
        asked = null
        kind = null
        stopped = null
    }

    private fun ask() {
        val words = asked ?: return
        val kind = kind
        val before = answers[kind]?.list
        answers[kind] = Found(before ?: Found().list, loading = true)
        jobs[kind]?.cancel()
        jobs[kind] = scope.launch {
            online.search(words, universe, setOfNotNull(kind)).collect {
                // Asked again, the sources answer one by one: what is there stays meanwhile.
                if (!it.loading || it.list.items.size >= before?.items.orEmpty().size)
                    answers[kind] = it.copy(list = it.list.copy(items = it.list.items.once()))
            }
            answers[kind]?.let { answers[kind] = it.copy(loading = false) }
        }
    }

    override fun again() {
        val after = stopped != null
        stopped = null
        if (after) more() else ask()
    }

    override fun more() {
        val kind = kind
        val found = answers[kind] ?: return
        val next = found.list.next ?: return
        if (found.loading || stopped != null) return
        answers[kind] = found.copy(loading = true)
        jobs[kind] = scope.launch {
            val answer = online.more(next)
            answers[kind] =
                if (answer is Answer.Ok) {
                    val items = (found.list.items + answer.value.items).once()
                    found.copy(list = answer.value.copy(items = items))
                } else found
            // Another kind may be shown by now: it is asked again when this one comes back.
            if (answer is Answer.Failed && kind == this@Search.kind) stopped = answer.problem
        }
    }
}

/** A source may give the same one twice. */
private fun List<Item>.once() = distinctBy { it.id }

/**
 * The searches that are open, each under its page. Their words are kept when Android stops the app.
 */
internal class Searches(saved: List<String> = emptyList()) {
    private val all = LinkedHashMap<String, Search>()

    /** Those that were open before, until their page is shown again. */
    private val before =
        saved.chunked(3).filter { it.size == 3 }.associateByTo(LinkedHashMap()) { it.first() }

    /** The one of a [page], made the first time. */
    fun of(page: String, make: (words: String, asked: String?) -> Search): Search {
        val kept = before.remove(page)
        val search =
            all.remove(page)
                ?: make(kept?.get(1).orEmpty(), kept?.get(2)?.takeIf { it.isNotEmpty() })
        // The last one read is the last one forgotten.
        all[page] = search
        if (all.size > KEPT) all.remove(all.keys.first())?.close()
        return search
    }

    fun turn() = all.values.forEach { it.turn() }

    fun saved(): List<String> {
        val open = all.map { (page, it) -> listOf(page, "${it.field.text}", it.asked.orEmpty()) }
        return (before.values + open).takeLast(KEPT).flatten()
    }
}

private const val KEPT = 16

@Composable
internal fun rememberSearches(): Searches =
    rememberSaveable(saver = listSaver({ it.saved() }, ::Searches)) { Searches() }
