package org.vehicoule.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState.InProgress
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.vehicoule.api.Entry
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Repeat
import org.vehicoule.api.Status
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.why
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.not_played
import org.vehicoule.app.res.resume
import org.vehicoule.app.res.stopped
import org.vehicoule.app.shell.Over
import org.vehicoule.app.shell.Saying

internal val PlayerState.playing
    get() = status == Status.PLAYING || status == Status.LOADING

/** What the player shows. Once stopped it shows nothing, even if the queue is still there. */
internal val PlayerState.shown: Entry?
    get() = current.takeIf { status != Status.STOPPED }

/** 0 when its length is not known. */
internal val PlayerState.part: Float
    get() {
        val length = durationMs?.takeIf { it > 0 } ?: return 0f
        return (clock.now().toFloat() / length).coerceIn(0f, 1f)
    }

/** Pushed away, it stops, and what was heard can go on from the same second. */
@Composable
internal fun rememberGrowth(player: Player, saying: Saying): Growth {
    val scope = rememberCoroutineScope()
    return rememberGrowth {
        val state = player.state.value
        val entry = state.shown ?: return@rememberGrowth
        val position = state.clock.now()
        player.stop()
        scope.launch {
            val resumes = saying.say(getString(Res.string.stopped), getString(Res.string.resume))
            // Something else may play since, from another queue.
            val still = player.queue.value.entries.any { it.id == entry.id }
            if (resumes && still && player.state.value.shown == null) {
                player.jump(entry.id)
                player.seek(position)
            }
        }
    }
}

/** Why something does not play. Another one may play already: the words stay their time. */
@Composable
internal fun SayProblems(player: Player, saying: Saying) =
    LaunchedEffect(player, saying) {
        player.state
            .map { it.problem to it.failed }
            .distinctUntilChanged()
            // What was there before these screens was said already.
            .drop(1)
            .collect { (problem, failed) ->
                if (problem != null)
                    launch {
                        val why = getString(problem.why)
                        val _ =
                            saying.say(
                                failed?.let { getString(Res.string.not_played, it.item.title, why) }
                                    ?: why,
                                null,
                            )
                    }
            }
    }

/** The place of the small player: none when nothing plays. */
@Composable
internal fun SmallPlayerPlace(growth: Growth, player: Player, modifier: Modifier) {
    val state by player.state.collectAsState()
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        state.shown != null,
        modifier,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(),
        exit = ExitTransition.None,
    ) {
        val item = state.shown?.item ?: return@AnimatedVisibility
        SmallPlayer(
            growth,
            item,
            state.playing,
            { state.part },
            { if (it) player.resume() else player.pause() },
        )
    }
}

/** Over everything else. [said] is what tells what was done, while the page's own is covered. */
@Composable
internal fun LargePlayerPlace(
    growth: Growth,
    player: Player,
    sung: Sung?,
    said: @Composable (Modifier) -> Unit,
) {
    val state by player.state.collectAsState()
    val entry = state.shown
    // Nothing plays any more: the next time, it starts small.
    LaunchedEffect(entry == null) { if (entry == null) growth.close() }
    if (entry == null) return
    val near = rememberNear(entry, player, state.repeat)
    LargePlayer(growth, near, state, player, sung)
    // A row of the queue may open the page of its album: it is seen.
    val places = LocalActions.current.places
    LaunchedEffect(places) {
        snapshotFlow { places.moves }.drop(1).collect { if (growth.large) growth.go(false) }
    }
    if (growth.large) Over(places) { growth.go(false) }
    if (growth.large)
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            said(Modifier.align(Alignment.BottomCenter))
        }
    val back = rememberNavigationEventState(NavigationEventInfo.None)
    LaunchedEffect(back) {
        snapshotFlow { (back.transitionState as? InProgress)?.latestEvent?.progress }
            .collect { growth.peek(it) }
    }
    NavigationBackHandler(
        back,
        isBackEnabled = growth.large,
        onBackCompleted = { growth.go(false) },
    )
}

/** What plays, and what comes before and after it. */
@Composable
internal fun rememberNear(entry: Entry, player: Player, repeat: Repeat): Near {
    val queue by player.queue.collectAsState()
    return remember(queue, entry, repeat) {
        // For a moment, one of the two may be ahead of the other.
        val at = queue.current.takeIf { queue.entries.getOrNull(it)?.id == entry.id }
        fun next(by: Int): Entry? {
            val to = (at ?: return null) + by
            val all = queue.entries
            // The queue starts again, as with the buttons.
            val turns = repeat == Repeat.ALL && all.size > 1
            return all.getOrNull(if (turns) to.mod(all.size) else to)
        }
        Near(entry, next(-1), next(1))
    }
}
