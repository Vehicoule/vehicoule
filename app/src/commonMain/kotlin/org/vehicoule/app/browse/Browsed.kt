package org.vehicoule.app.browse

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Row

/** What comes little by little from the plugins, as the end of its page is reached. */
internal interface Coming {
    val loading: Boolean
    val problems: List<PluginProblem>
    val next: Next?

    /** Why there is no more of it, until it is asked for again. */
    val stopped: Problem?

    /** Asks again for what is missing: what follows, or the sources that did not answer. */
    fun again()

    fun more()
}

/** A source that answers again with what it was asked before would never end. */
internal class Ends {
    private val asked = HashSet<Next>()

    /** What to ask after [now], if it is something new. */
    fun after(now: Next, next: Next?): Next? {
        asked += now
        return next?.takeIf { it !in asked }
    }
}

/** What the plugins give for a [place]: its page, and those that follow as one scrolls. */
@Stable
internal class Browsed(
    private val online: Online,
    private val place: Place,
    private val scope: CoroutineScope,
) : Coming {
    var page by mutableStateOf(Page(loading = true))
        private set

    override var stopped by mutableStateOf<Problem?>(null)
        private set

    override val loading
        get() = page.loading

    override val problems
        get() = page.problems

    override val next
        get() = page.next

    private var job: Job? = null
    private var ends = Ends()

    init {
        ask()
    }

    override fun again() {
        val after = stopped != null
        stopped = null
        if (after) more() else ask()
    }

    private fun ask() {
        job?.cancel()
        ends = Ends()
        val before = page
        job = scope.launch {
            page = page.copy(loading = true, problems = emptyList())
            online.page(place).collect {
                // Asked again, the sources answer one by one: what is there stays meanwhile, and
                // for good when one of them does not answer.
                page = if (!it.loading && it.problems.isEmpty()) it else before.with(it)
            }
            page = page.copy(loading = false)
        }
    }

    override fun more() {
        val next = page.next ?: return
        if (page.loading || stopped != null) return
        page = page.copy(loading = true)
        job = scope.launch {
            when (val answer = online.morePage(next)) {
                is Answer.Ok -> {
                    val more = answer.value
                    page = (page + more).copy(next = ends.after(next, more.next), loading = false)
                }
                is Answer.Failed -> {
                    stopped = answer.problem
                    page = page.copy(loading = false)
                }
            }
        }
    }

    /** No page shows it any more. */
    fun close() {
        job?.cancel()
    }
}

/** What [now] brings is added: nothing of what was there goes away. */
private fun Page.with(now: Page): Page {
    val new = now.rows.toMutableList()
    val kept = rows.map { row ->
        val same = new.find(row::isStill) ?: return@map row
        new -= same
        same.copy(items = (row.items + same.items).distinctBy { it.id })
    }
    return now.copy(
        rows = kept + new,
        categories = (categories + now.categories).distinctBy { it.place.source },
        next = now.next ?: next,
    )
}

/**
 * As for a row that goes on, in [Page.plus]: without a title, it is named after what it holds. Two
 * sources may use the same words, and lead to their own pages.
 */
private fun Row.isStill(other: Row) =
    title == other.title &&
        (more == null || other.more == null || more == other.more) &&
        (title.isNotEmpty() || items.firstOrNull()?.kind == other.items.firstOrNull()?.kind)

/**
 * Nothing to show, and nothing more to come, though everything answered. Otherwise the page says
 * what went wrong.
 */
internal val Browsed.nothingThere
    get() =
        !loading &&
            problems.isEmpty() &&
            stopped == null &&
            next == null &&
            page.categories.isEmpty() &&
            page.rows.all { it.items.isEmpty() }
