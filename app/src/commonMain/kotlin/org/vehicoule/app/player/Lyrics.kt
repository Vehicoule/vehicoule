package org.vehicoule.app.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Clock
import org.vehicoule.api.Item
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.api.Problem
import org.vehicoule.app.browse.Less
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.playingNow
import org.vehicoule.app.lists.words
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.instrumental
import org.vehicoule.app.res.lyrics_close
import org.vehicoule.app.res.lyrics_none
import org.vehicoule.app.shell.Above
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.Side
import org.vehicoule.app.shell.nothing
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.VehicouleTheme
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.close
import org.vehicoule.design.res.lyrics

/**
 * The lyrics of what plays: whether they are [on], and what was [found], null until it is known.
 */
internal class Sung(
    val on: Boolean,
    val found: Answer<Lyrics>?,
    val again: () -> Unit,
    val onChange: (Boolean) -> Unit,
)

/** They are only asked for once they are shown. */
@Composable
internal fun rememberSung(
    online: Online,
    item: Item?,
    on: Boolean,
    onChange: (Boolean) -> Unit,
): Sung {
    var found by remember(item?.id) { mutableStateOf<Answer<Lyrics>?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(item?.id, on, turn) {
        if (!on || item == null || found is Answer.Ok) return@LaunchedEffect
        found = null
        found = online.lyrics(item)
    }
    val change by rememberUpdatedState(onChange)
    return remember(on, found) { Sung(on, found, { turn++ }) { change(it) } }
}

/**
 * The lines, the one that is sung in full ink a little above the middle. Touching one goes there.
 * They stay where a finger put them for a while, then follow again. [head] goes away with them.
 */
@Composable
internal fun SungLines(
    sung: Sung,
    clock: Clock,
    player: Player,
    list: LazyListState,
    style: TextStyle,
    edge: Dp,
    top: Dp,
    modifier: Modifier,
    foot: Dp = 16.dp,
    head: (@Composable () -> Unit)? = null,
) {
    val found = sung.found
    val lyrics = (found as? Answer.Ok)?.value
    val lines = (lyrics as? Lyrics.Synced)?.lines.orEmpty()
    val now = rememberLine(lines, clock)
    Follow(list, lines, now, above = if (head == null) 0 else 1)
    // Another song starts at its top.
    if (found == null) LaunchedEffect(list) { list.scrollToItem(0) }
    LazyColumn(
        modifier,
        list,
        PaddingValues(start = edge, top = top, end = edge, bottom = foot),
    ) {
        if (head != null) item("head") { head() }
        when {
            found == null -> loading()
            found is Answer.Failed && found.problem == Problem.NOT_FOUND ->
                nothing(Design.drawable.lyrics) { stringResource(Res.string.lyrics_none) }
            found is Answer.Failed ->
                item("why") { Less(words(found.problem), Modifier, sung.again) }
            lyrics is Lyrics.Plain ->
                item("all") {
                    val ink = MaterialTheme.colorScheme.onSurface
                    BasicText(
                        lyrics.text,
                        style = MaterialTheme.typography.titleLarge,
                        color = { ink },
                    )
                }
            lyrics is Lyrics.Instrumental ->
                nothing(Design.drawable.lyrics) { stringResource(Res.string.instrumental) }
        }
        items(lines.size, { "line $it" }, { "line" }) { i ->
            val on by remember(now) { derivedStateOf { now.intValue == i } }
            Line(lines[i].text, on, style) { player.seek(lines[i].startMs) }
        }
        // The last line can come as high as the others.
        if (lines.isNotEmpty()) item("end") { Spacer(Modifier.fillParentMaxHeight(1f - SUNG)) }
    }
}

@Composable
private fun Line(text: String, on: Boolean, style: TextStyle, onClick: () -> Unit) {
    val part =
        animateFloatAsState(
            if (on) 1f else 0f,
            MaterialTheme.motionScheme.defaultEffectsSpec(),
        )
    val ink = MaterialTheme.colorScheme.onSurface
    val quiet = MaterialTheme.colorScheme.outline
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    BasicText(
        // A pause between two verses.
        text.ifBlank { "♪" },
        // What answers the finger is the line itself, which lights up. A keyboard has to see where
        // it is.
        Modifier.fillMaxWidth()
            .drawBehind {
                if (focused)
                    drawRoundRect(quiet, cornerRadius = CornerRadius(12.dp.toPx()), alpha = 0.3f)
            }
            .clickable(touch, indication = null, onClick = onClick)
            .playingNow(on)
            .padding(vertical = 10.dp),
        style = style,
        // Read when drawing.
        color = { lerp(quiet, ink, part.value) },
    )
}

/** Which one is sung: -1 before the first. It sleeps until the next one. */
@Composable
private fun rememberLine(lines: List<Lyrics.Line>, clock: Clock): IntState {
    val line = remember(lines) { mutableIntStateOf(lineAt(lines, clock.now())) }
    LaunchedEffect(lines, clock) {
        while (true) {
            val at = clock.now()
            line.intValue = lineAt(lines, at)
            val next = lines.getOrNull(line.intValue + 1) ?: break
            if (clock.speed <= 0f) break
            delay(((next.startMs - at) / clock.speed).toLong() + 1)
        }
    }
    return line
}

internal fun lineAt(lines: List<Lyrics.Line>, ms: Long) = lines.indexOfLast { it.startMs <= ms }

@Stable
private class Following {
    /** The list moves because of a line, not of a finger. */
    var moves by mutableStateOf(false)

    /** Someone reads elsewhere. */
    var left by mutableStateOf(false)
}

@Composable
private fun Follow(list: LazyListState, lines: List<Lyrics.Line>, now: IntState, above: Int) {
    if (lines.isEmpty()) return
    val following = remember(lines) { Following() }
    LaunchedEffect(following) {
        snapshotFlow { list.isScrollInProgress && !following.moves }
            .collectLatest { moves ->
                if (moves) following.left = true
                else if (following.left) {
                    delay(4_000)
                    following.left = false
                }
            }
    }
    LaunchedEffect(following, above) {
        var first = true
        snapshotFlow {
            val height = list.layoutInfo.viewportSize.height
            Triple(now.intValue.coerceAtLeast(0), following.left, height)
        }
            .collectLatest { (line, left, height) ->
                if (left || height == 0) return@collectLatest
                following.moves = true
                try {
                    list.show(line, above, height, atOnce = first)
                } finally {
                    following.moves = false
                }
                first = false
            }
    }
}

/** How far down the line that is sung stays, as a part of the height. */
private const val SUNG = 0.35f

/** [above] items come before the lines. */
private suspend fun LazyListState.show(line: Int, above: Int, height: Int, atOnce: Boolean) {
    val wanted = height * SUNG
    val at = line + above
    val there = layoutInfo.visibleItemsInfo.find { it.index == at }
    when {
        atOnce -> scrollToItem(at, -wanted.toInt())
        there == null -> animateScrollToItem(at, -wanted.toInt())
        else -> animateScrollBy(there.offset - wanted, spring(stiffness = 180f))
    }
}

/** On a wide window they take the middle, in the dark, and the player does not move. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LyricsPage(sung: Sung, player: Player, modifier: Modifier) =
    VehicouleTheme(dark = true) {
        Surface(modifier) {
            val state by player.state.collectAsState()
            Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
                SungLines(
                    sung,
                    state.clock,
                    player,
                    rememberLazyListState(),
                    MaterialTheme.typography.displaySmallEmphasized,
                    edge = 56.dp,
                    top = 24.dp,
                    Modifier.padding(top = Above).widthIn(max = 840.dp).fillMaxSize(),
                )
                Box(
                    Modifier.align(Alignment.TopStart).padding(horizontal = Side, vertical = 8.dp),
                ) {
                    Named(stringResource(Res.string.lyrics_close), under = true) {
                        FilledTonalIconButton(
                            { sung.onChange(false) },
                            Joined.icon(0, 1),
                            Modifier.minimumInteractiveComponentSize().size(48.dp, 40.dp),
                            colors = Quiet.icon,
                        ) {
                            Icon(painterResource(Design.drawable.close), it)
                        }
                    }
                }
            }
        }
    }
