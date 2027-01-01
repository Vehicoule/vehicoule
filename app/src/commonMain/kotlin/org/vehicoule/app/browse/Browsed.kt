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
        job = scope.launch {
            page = page.copy(loading = true, problems = emptyList())
            online.page(place).collect {
                // Asked again, the sources answer one by one: what is there stays meanwhile.
                if (!it.loading || it.has(page)) page = it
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
                is Answer.Ok -> page = page.with(answer.value)
                is Answer.Failed -> {
                    stopped = answer.problem
                    page = page.copy(loading = false)
                }
            }
        }
    }
}

/** Whether nothing of [before] would go away. */
private fun Page.has(before: Page) =
    rows.map { it.title }.containsAll(before.rows.map { it.title }) &&
        categories.map { it.place.source }.containsAll(before.categories.map { it.place.source })

/** Without a title, a row is named after what it holds: another kind is another row. */
private fun Row.goesOnWith(next: Row) =
    title == next.title &&
        (title.isNotEmpty() || items.firstOrNull()?.kind == next.items.firstOrNull()?.kind)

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

/** With the page that followed. A row that goes on has the title of the last one. */
internal fun Page.with(more: Page): Page {
    val last = rows.lastOrNull()
    val first = more.rows.firstOrNull()
    val rows =
        if (last == null || first == null || !last.goesOnWith(first)) rows + more.rows
        else {
            val items = (last.items + first.items).distinctBy { it.id }
            rows.dropLast(1) + last.copy(items = items) + more.rows.drop(1)
        }
    return more.copy(
        rows = rows,
        categories = (categories + more.categories).distinctBy { it.place.source },
        problems = (problems + more.problems).distinct(),
        loading = false,
    )
}
