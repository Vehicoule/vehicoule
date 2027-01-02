package org.vehicoule.app.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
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
import org.vehicoule.app.lists.wholeTime
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.lyrics
import org.vehicoule.app.res.minutes
import org.vehicoule.app.res.next
import org.vehicoule.app.res.position
import org.vehicoule.app.res.previous
import org.vehicoule.app.res.repeat
import org.vehicoule.app.res.repeat_all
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
import org.vehicoule.design.res.lyrics
import org.vehicoule.design.res.lyrics_on
import org.vehicoule.design.res.next
import org.vehicoule.design.res.previous
import org.vehicoule.design.res.repeat
import org.vehicoule.design.res.repeat_one
import org.vehicoule.design.res.shuffle
import org.vehicoule.design.res.sleep

/** The height of the line of [Steps], which stays under the cover. */
internal val StepsHeight = 64.dp

/** Beside the play button. */
@Composable
internal fun Steps(player: Player, modifier: Modifier) =
    Forwards(modifier.padding(start = Edge, end = Play + Edge * 2)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Joined.space)) {
            val one = Modifier.weight(1f)
            Step(
                0,
                Design.drawable.previous,
                stringResource(Res.string.previous),
                one,
                height = 48.dp,
            ) {
                player.previous()
            }
            Step(1, Design.drawable.next, stringResource(Res.string.next), one, height = 48.dp) {
                player.next()
            }
        }
    }

/** The time, then how the queue goes on. [shown] is false while nobody sees it. */
@Composable
internal fun Progress(
    shown: () -> Boolean,
    state: PlayerState,
    player: Player,
    sung: Sung?,
    /** The lyrics are over it: what corrects them takes the place of how the queue goes on. */
    reads: Boolean,
    modifier: Modifier,
) =
    Column(modifier) {
        val length = state.durationMs?.takeIf { it > 0 }
        // Nothing moves for nobody.
        val playing = state.playing && shown()
        Forwards(Modifier.padding(top = 12.dp)) {
            // Where the finger was on another song says nothing of this one.
            key(state.current?.id) {
                // Where the finger is on the bar, while it is there.
                var wanted by remember { mutableStateOf<Float?>(null) }
                SeekBar(
                    { state.part },
                    playing && length != null,
                    { if (length != null) player.seek((it * length).toLong()) },
                    stringResource(Res.string.position),
                    enabled = length != null,
                    said = { time((it * (length ?: 0)).toLong()) },
                    onHeld = { wanted = it },
                )
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Elapsed(state, playing) { wanted?.let { (it * (length ?: 0)).toLong() } }
                    if (length != null)
                        Text(wholeTime(length), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            Arrangement.spacedBy(Joined.space),
        ) {
            if (sung != null) LyricsButton(sung)
            Spacer(Modifier.weight(1f))
            if (reads && sung != null) {
                LyricsTools(sung)
                return@Row
            }
            Toggle(0, Design.drawable.shuffle, stringResource(Res.string.shuffle), state.shuffled) {
                player.shuffle(it)
            }
            val one = state.repeat == Repeat.ONE
            Toggle(
                1,
                if (one) Design.drawable.repeat_one else Design.drawable.repeat,
                stringResource(if (one) Res.string.repeat_one else Res.string.repeat),
                state.repeat != Repeat.OFF,
                if (state.repeat == Repeat.ALL) stringResource(Res.string.repeat_all) else null,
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
    height: Dp = 40.dp,
    onClick: () -> Unit,
) =
    Box(modifier) {
        Named(name, under = true) {
            FilledTonalIconButton(
                onClick,
                Joined.icon(index, 2),
                Modifier.minimumInteractiveComponentSize().fillMaxWidth().height(height).semantics {
                    if (on != null) toggleableState = ToggleableState(on)
                },
                colors = Quiet.icon,
            ) {
                Icon(painterResource(icon), name)
            }
        }
    }

/** Changes once per second, and composes nothing but itself. */
@Composable
private fun Elapsed(state: PlayerState, playing: Boolean, wanted: () -> Long?) {
    var now by remember { mutableLongStateOf(state.clock.now()) }
    LaunchedEffect(state.clock, playing) {
        now = state.clock.now()
        while (playing && state.clock.speed > 0f) {
            delay(((1000 - now % 1000) / state.clock.speed).toLong() + 1)
            now = state.clock.now()
        }
    }
    Text(
        time(wanted() ?: state.durationMs?.let { now.coerceAtMost(it) } ?: now),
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
    /** What a screen reader says in place of on and off. */
    words: String? = null,
    onChange: (Boolean) -> Unit,
) =
    Named(name, under = true) {
        ToggleButton(
            on,
            onChange,
            Modifier.minimumInteractiveComponentSize().size(52.dp, 40.dp).semantics {
                if (words != null) stateDescription = words
            },
            shapes = Joined.toggle(index, 3),
            colors = inInk(),
            contentPadding = PaddingValues(0.dp),
        ) {
            Icon(painterResource(icon), it, Modifier.size(24.dp))
        }
    }

/** In ink like the buttons beside them: grey would look as if they were off. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun inInk() =
    ToggleButtonDefaults.colors(contentColor = MaterialTheme.colorScheme.onSurface)

/** With its word, unless large text leaves no room for it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LyricsButton(sung: Sung) {
    val name = stringResource(Res.string.lyrics)
    val large = LocalDensity.current.fontScale > 1.3f
    ToggleButton(
        sung.on,
        sung.onChange,
        Modifier.minimumInteractiveComponentSize().height(40.dp),
        shapes = Joined.toggle(0, 1),
        colors = inInk(),
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) {
        Icon(
            painterResource(if (sung.on) Design.drawable.lyrics_on else Design.drawable.lyrics),
            name.takeIf { large },
            Modifier.size(20.dp),
        )
        if (!large) Text(name, Modifier.padding(start = 8.dp), maxLines = 1)
    }
}

@Composable
private fun SleepTimer(sleep: Sleep?, onSleep: (Sleep?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(Res.string.sleep)
    val chosen =
        when (sleep) {
            null -> null
            is Sleep.After ->
                stringResource(Res.string.minutes, sleep.duration.inWholeMinutes.toInt())
            Sleep.EndOfItem -> stringResource(Res.string.sleep_end)
        }
    // Its menu is on its own edge.
    Box {
        Toggle(2, Design.drawable.sleep, name, sleep != null, chosen) { open = true }
        if (open) SleepChoices(sleep, onSleep, name) { open = false }
    }
}

@Composable
private fun SleepChoices(
    sleep: Sleep?,
    onSleep: (Sleep?) -> Unit,
    name: String,
    onClose: () -> Unit,
) {
    val times =
        listOf(15, 30, 45, 60).map {
            val lasts = it.minutes
            Choice(
                stringResource(Res.string.minutes, it),
                chosen = (sleep as? Sleep.After)?.duration == lasts,
            ) {
                // From now, not from when the menu opened.
                onSleep(Sleep.After(lasts))
            }
        } +
            Choice(
                stringResource(Res.string.sleep_end),
                chosen = sleep == Sleep.EndOfItem,
            ) {
                onSleep(Sleep.EndOfItem)
            }
    val off = Choice(stringResource(Res.string.sleep_off)) { onSleep(null) }
    Choices(listOfNotNull(times, listOf(off).takeIf { sleep != null }), onClose, name)
}
