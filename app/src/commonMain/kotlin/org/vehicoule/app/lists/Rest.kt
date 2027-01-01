package org.vehicoule.app.lists

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Online
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.app.browse.Coming
import org.vehicoule.app.browse.Ends

/** What follows the [first] tracks of a long album or playlist, as one scrolls. */
@Stable
internal class Rest(
    private val online: Online,
    val first: ItemList,
    private val scope: CoroutineScope,
) : Coming {
    var list by mutableStateOf(first)
        private set

    override var loading by mutableStateOf(false)
        private set

    override var stopped by mutableStateOf<Problem?>(null)
        private set

    override val problems
        get() = emptyList<PluginProblem>()

    override val next
        get() = list.next

    private var job: Job? = null
    private val ends = Ends()

    override fun again() {
        stopped = null
        more()
    }

    override fun more() {
        val next = list.next ?: return
        if (loading || stopped != null) return
        loading = true
        job = scope.launch {
            when (val answer = online.more(next)) {
                is Answer.Ok -> {
                    val more = answer.value
                    list = (list + more).copy(next = ends.after(next, more.next))
                }
                is Answer.Failed -> stopped = answer.problem
            }
            loading = false
        }
    }

    /** No page shows it any more. */
    fun close() {
        job?.cancel()
    }
}

/** Kept with the last pages: coming back does not ask for it again. Null when nothing follows. */
@Composable
internal fun rememberRest(id: ItemId, details: Details): Rest? {
    val actions = LocalActions.current
    return remember(actions, actions.turn, id, details.content) {
        details.content.takeIf { it.next != null }?.let { actions.rest(id, it) }
    }
}
