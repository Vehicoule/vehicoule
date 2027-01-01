package org.vehicoule.app.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.app.lists.Choice
import org.vehicoule.app.lists.Choices
import org.vehicoule.app.lists.time
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.minutes
import org.vehicoule.app.res.next
import org.vehicoule.app.res.position
import org.vehicoule.app.res.previous
import org.vehicoule.app.res.repeat
import org.vehicoule.app.res.repeat_one
import org.vehicoule.app.res.shuffle
import org.vehicoule.app.res.sleep
import org.vehicoule.app.res.sleep_end
import org.vehicoule.app.res.sleep_off
import org.vehicoule.app.shell.Named
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.SeekBar
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.next
import org.vehicoule.design.res.previous
import org.vehicoule.design.res.repeat
import org.vehicoule.design.res.repeat_one
import org.vehicoule.design.res.shuffle
import org.vehicoule.design.res.sleep

/** Under the cover. [shown] is false while nobody sees it. */
@Composable
internal fun Controls(
    shown: () -> Boolean,
    state: PlayerState,
    player: Player,
    modifier: Modifier = Modifier,
) =
    Column(modifier.padding(horizontal = Edge)) {
        Forwards(Modifier.padding(end = Play + Edge)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Joined.space)) {
                val one = Modifier.weight(1f).height(40.dp)
                Step(0, Design.drawable.previous, stringResource(Res.string.previous), one) {
                    player.previous()
                }
                Step(1, Design.drawable.next, stringResource(Res.string.next), one) {
                    player.next()
                }
            }
        }
        val length = state.durationMs?.takeIf { it > 0 }
        // Nothing moves for nobody.
        val playing = state.playing && shown()
        Forwards(Modifier.padding(top = 20.dp)) {
            SeekBar(
                { state.part },
                playing && length != null,
                { if (length != null) player.seek((it * length).toLong()) },
                stringResource(Res.string.position),
            )
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Elapsed(state, playing)
                if (length != null) Text(time(length), style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            Arrangement.spacedBy(Joined.space, Alignment.End),
        ) {
            Toggle(0, Design.drawable.shuffle, stringResource(Res.string.shuffle), state.shuffled) {
                player.shuffle(it)
            }
            val one = state.repeat == Repeat.ONE
            Toggle(
                1,
                if (one) Design.drawable.repeat_one else Design.drawable.repeat,
                stringResource(if (one) Res.string.repeat_one else Res.string.repeat),
                state.repeat != Repeat.OFF,
            ) {
                val all = Repeat.entries
                player.repeat(all[(state.repeat.ordinal + 1) % all.size])
            }
            SleepTimer(state.sleep, player::sleep)
        }
    }

/** Time goes to the right in every language, as on the buttons of a real player. */
@Composable
internal fun Forwards(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Column(modifier) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content)
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Step(
    index: Int,
    icon: DrawableResource,
    name: String,
    modifier: Modifier,
    on: Boolean? = null,
    onClick: () -> Unit,
) =
    FilledTonalIconButton(
        onClick,
        Joined.icon(index, 2),
        modifier.semantics { if (on != null) toggleableState = ToggleableState(on) },
        colors = Quiet.icon,
    ) {
        Icon(painterResource(icon), name)
    }

/** Changes once per second, and composes nothing but itself. */
@Composable
private fun Elapsed(state: PlayerState, playing: Boolean) {
    var now by remember { mutableLongStateOf(state.clock.now()) }
    LaunchedEffect(state.clock, playing) {
        now = state.clock.now()
        while (playing && state.clock.speed > 0f) {
            delay(((1000 - now % 1000) / state.clock.speed).toLong() + 1)
            now = state.clock.now()
        }
    }
    Text(
        time(state.durationMs?.let { now.coerceAtMost(it) } ?: now),
        style = MaterialTheme.typography.labelMedium,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Toggle(
    index: Int,
    icon: DrawableResource,
    name: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) =
    Named(name) {
        ToggleButton(
            on,
            onChange,
            Modifier.size(52.dp, 40.dp),
            shapes = Joined.toggle(index, 3),
            contentPadding = PaddingValues(0.dp),
        ) {
            Icon(painterResource(icon), it, Modifier.size(24.dp))
        }
    }

@Composable
private fun SleepTimer(sleep: Sleep?, onSleep: (Sleep?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(Res.string.sleep)
    Toggle(2, Design.drawable.sleep, name, sleep != null) { open = true }
    if (!open) return
    val times =
        listOf(15, 30, 45, 60).map {
            val after = Sleep.After(it.minutes)
            Choice(stringResource(Res.string.minutes, it), chosen = sleep == after) {
                onSleep(after)
            }
        } +
            Choice(
                stringResource(Res.string.sleep_end),
                chosen = sleep == Sleep.EndOfItem,
            ) {
                onSleep(Sleep.EndOfItem)
            }
    val off = Choice(stringResource(Res.string.sleep_off)) { onSleep(null) }
    Choices(listOfNotNull(times, listOf(off).takeIf { sleep != null }), { open = false }, name)
}
