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
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Online
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList
import org.vehicoule.app.Latest

/** What the library has for some [words]. */
internal class Mine(val words: String, val items: List<Item>, val lists: List<UserList>)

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
    /** All it shows until other words are written. */
    private val only: Kind? = null,
) : Coming {
    private val first = words

    val field = TextFieldState(words)

    val words
        get() = field.text.toString().trim()

    /** Read by the whole page: it changes with the first letter, not with each one. */
    val empty by derivedStateOf { this.words.isEmpty() }

    /** The words the sources were asked for. Null as soon as they change. */
    var asked by mutableStateOf(asked)
        private set

    /** Only this one is shown. Null is everything. */
    var kind by mutableStateOf(only)
        private set

    private var mine by mutableStateOf<Mine?>(null)
    private val answers = mutableStateMapOf<Kind?, Found>()
    private val jobs = mutableMapOf<Kind?, Job>()
    private val ends = mutableMapOf<Kind?, Ends>()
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

    /** The user's own playlists. */
    val lists: List<UserList>
        get() = mine?.lists?.takeIf { kind == null || kind == Kind.PLAYLIST }.orEmpty()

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
            mine =
                if (it.isEmpty()) Mine(it, emptyList(), emptyList())
                else Mine(it, library.search(it, universe), library.searchLists(it, universe))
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

    /** The library changed: what it has for the same words is read again. */
    fun lookAgain() {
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
        kind = only.takeIf { words == first }
        stopped = null
    }

    private fun ask() {
        val words = asked ?: return
        val kind = kind
        val before = answers[kind]?.list
        answers[kind] = Found(before ?: Found().list, loading = true)
        jobs[kind]?.cancel()
        ends[kind] = Ends()
        jobs[kind] = scope.launch {
            online.search(words, universe, setOfNotNull(kind)).collect {
                // Asked again, the sources answer one by one: what is there stays meanwhile, and
                // for good when one of them does not answer.
                val fewer = before != null && it.list.items.size < before.items.size
                if (!fewer || !it.loading && it.problems.isEmpty())
                    answers[kind] = it.copy(list = it.list.copy(items = it.list.items.once()))
                else if (!it.loading) answers[kind] = it.copy(list = before)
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
                    val after = ends.getOrPut(kind, ::Ends).after(next, answer.value.next)
                    found.copy(list = ItemList(items, after))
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
    private val all = Latest<String, Search>(Search::close)

    /** Those that were open before, until their page is shown again. */
    private val before =
        saved.chunked(3).filter { it.size == 3 }.associateByTo(LinkedHashMap()) { it.first() }

    /** The one of a [page], made the first time. */
    fun of(page: String, make: (words: String, asked: String?) -> Search): Search {
        val kept = before.remove(page)
        return all.of(page) {
            make(kept?.get(1).orEmpty(), kept?.get(2)?.takeIf { it.isNotEmpty() })
        }
    }

    fun turn() = all.entries.values.forEach { it.turn() }

    fun lookAgain() = all.entries.values.forEach { it.lookAgain() }

    fun saved(): List<String> {
        val open =
            all.entries.map { (page, it) -> listOf(page, "${it.field.text}", it.asked.orEmpty()) }
        return (before.values + open).takeLast(Latest.KEPT).flatten()
    }
}

@Composable
internal fun rememberSearches(): Searches =
    rememberSaveable(saver = listSaver({ it.saved() }, ::Searches)) { Searches() }
