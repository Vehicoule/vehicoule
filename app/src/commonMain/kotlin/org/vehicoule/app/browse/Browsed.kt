package org.vehicoule.app.browse

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.Problem

/** What the plugins give for a [place]: its page, and those that follow as one scrolls. */
@Stable
internal class Browsed(
    private val online: Online,
    private val place: Place,
    private val scope: CoroutineScope,
) {
    var page by mutableStateOf(Page(loading = true))
        private set

    /** Why there is no more of it, until it is asked for again. */
    var stopped by mutableStateOf<Problem?>(null)
        private set

    private var job: Job? = null

    init {
        ask()
    }

    /** Asks again for what is missing: the page after, or the sources that did not answer. */
    fun again() {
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
                if (!it.loading || it.rows.size >= page.rows.size) page = it
            }
            page = page.copy(loading = false)
        }
    }

    fun more() {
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

/** With the page that followed. A row that goes on has the title of the last one. */
internal fun Page.with(more: Page): Page {
    val last = rows.lastOrNull()
    val first = more.rows.firstOrNull()
    val rows =
        if (last == null || first == null || last.title != first.title) rows + more.rows
        else {
            val items = (last.items + first.items).distinctBy { it.id }
            rows.dropLast(1) + last.copy(items = items) + more.rows.drop(1)
        }
    return more.copy(
        rows = rows,
        categories = (categories + more.categories).distinct(),
        problems = (problems + more.problems).distinct(),
        loading = false,
    )
}
