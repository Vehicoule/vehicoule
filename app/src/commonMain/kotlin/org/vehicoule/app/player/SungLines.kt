package org.vehicoule.app.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Clock
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Player
import org.vehicoule.api.Problem
import org.vehicoule.app.browse.Less
import org.vehicoule.app.lists.loading
import org.vehicoule.app.lists.playingNow
import org.vehicoule.app.lists.words
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.instrumental
import org.vehicoule.app.res.lyrics_from
import org.vehicoule.app.res.lyrics_none
import org.vehicoule.app.res.lyrics_plain
import org.vehicoule.app.shell.nothing
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.lyrics

/**
 * The lines, in white on something dark, the one that is sung in full and a little above the
 * middle. Touching one goes there. They stay where a finger put them for a while, then follow
 * again.
 */
@Composable
internal fun SungLines(
    sung: Sung,
    clock: Clock,
    player: Player,
    list: LazyListState,
    style: TextStyle,
    edges: PaddingValues,
    modifier: Modifier,
) {
    val found = sung.found
    val lyrics = sung.lyrics
    val lines = (lyrics as? Lyrics.Synced)?.lines.orEmpty()
    val verses = remember(lyrics) { (lyrics as? Lyrics.Plain)?.verses().orEmpty() }
    val now = rememberPassed(remember(lines) { lines.map { it.startMs } }, clock)
    val following = remember(lines) { Following() }
    if (lines.isNotEmpty()) Follow(following, list, now, style)
    // Another song starts at its top, and so does a text that nothing follows.
    if (lines.isEmpty()) LaunchedEffect(list, lyrics) { list.scrollToItem(0) }
    LazyColumn(modifier, list, edges) {
        when {
            found == null -> loading()
            found is Answer.Failed && found.problem == Problem.NOT_FOUND ->
                nothing(Design.drawable.lyrics, { Look(sung) }) {
                    stringResource(Res.string.lyrics_none)
                }
            found is Answer.Failed ->
                item("why") { Less(words(found.problem), Modifier, sung.again) }
            lyrics is Lyrics.Plain -> {
                item("plain") {
                    Text(
                        stringResource(Res.string.lyrics_plain),
                        Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                items(verses.size, { "verse $it" }, { "verse" }) { i ->
                    // Further apart than the rows of a long line, and the verses more.
                    if (verses[i].isEmpty()) Spacer(Modifier.height(28.dp))
                    else Text(verses[i], Modifier.padding(vertical = 6.dp), style = style)
                }
            }
            lyrics is Lyrics.Instrumental ->
                nothing(Design.drawable.lyrics) { stringResource(Res.string.instrumental) }
        }
        items(lines.size, { "line $it" }, { "line" }) { i ->
            val on by remember(now) { derivedStateOf { now.intValue == i } }
            Line(lines[i], on, clock, style) {
                player.seek(lines[i].startMs)
                following.left = false
            }
        }
        // The last line can come as high as the others.
        if (lines.isNotEmpty()) item("end") { Spacer(Modifier.fillParentMaxHeight(1f - SUNG)) }
    }
}

/** With the times of its words, each one lights up when it is sung. */
@Composable
private fun Line(
    line: Lyrics.Line,
    on: Boolean,
    clock: Clock,
    style: TextStyle,
    onClick: () -> Unit,
) {
    val part =
        animateFloatAsState(
            if (on) 1f else 0f,
            MaterialTheme.motionScheme.defaultEffectsSpec(),
        )
    val ink = MaterialTheme.colorScheme.onSurface
    val from = stringResource(Res.string.lyrics_from)
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    val ends = remember(line) { line.ends() }
    val words = if (ends.isEmpty()) null else rememberWords(line, clock)
    val laid = remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        // A pause between two verses.
        line.text.ifBlank { "♪" },
        // What answers the finger is the line itself, which lights up. A keyboard has to see where
        // it is.
        Modifier.fillMaxWidth()
            .drawBehind {
                if (focused)
                    drawRoundRect(ink, cornerRadius = CornerRadius(12.dp.toPx()), alpha = 0.2f)
            }
            .clickable(touch, indication = null, onClickLabel = from, onClick = onClick)
            .playingNow(on)
            .padding(vertical = 10.dp)
            .drawWithContent {
                drawContent()
                val text = laid.value ?: return@drawWithContent
                // All of those before, and a part of the one that comes.
                val sung = words?.value?.coerceIn(0f, ends.size.toFloat()) ?: return@drawWithContent
                val whole = sung.toInt()
                val before = if (whole == 0) 0 else ends[whole - 1]
                light(text, 0, before, ink, part.value)
                if (whole < ends.size)
                    light(text, before, ends[whole], ink, part.value * (sung - whole))
            },
        style = style,
        onTextLayout = { laid.value = it },
        // Read when drawing.
        color = { ink.copy(alpha = if (words == null) lerp(Dim, 1f, part.value) else Dim) },
    )
}

private const val Dim = 0.6f

/** How many of its words are sung. Between two numbers, one lights up. */
@Composable
private fun rememberWords(line: Lyrics.Line, clock: Clock): State<Float> {
    val times = remember(line) { line.words.map { it.startMs } }
    val passed by rememberPassed(times, clock)
    return animateFloatAsState(passed + 1f, MaterialTheme.motionScheme.fastEffectsSpec())
}

/** Draws a part of the [text] again, over itself. */
private fun DrawScope.light(text: TextLayoutResult, from: Int, to: Int, ink: Color, alpha: Float) {
    if (from == to || alpha <= 0f) return
    clipPath(text.getPathForRange(from, to)) { drawText(text, ink, alpha = alpha) }
}

/** How many of these times are passed, less one: -1 before the first. It sleeps until the next. */
@Composable
private fun rememberPassed(times: List<Long>, clock: Clock): IntState {
    val passed = remember(times) { mutableIntStateOf(times.lastPassed(clock.now())) }
    LaunchedEffect(times, clock) {
        while (true) {
            val at = clock.now()
            passed.intValue = times.lastPassed(at)
            val next = times.getOrNull(passed.intValue + 1) ?: break
            if (clock.speed <= 0f) break
            delay(((next - at) / clock.speed).toLong() + 1)
        }
    }
    return passed
}

internal fun List<Long>.lastPassed(ms: Long) = indexOfLast { it <= ms }

/** Where each word ends in the text of its line: nothing when they are not those of the text. */
internal fun Lyrics.Line.ends(): List<Int> {
    var at = 0
    return words.map {
        val word = it.text.trim()
        val from = text.indexOf(word, at)
        if (from < 0) return emptyList()
        at = from + word.length
        at
    }
}

/** Its lines, and an empty one between two verses. */
internal fun Lyrics.Plain.verses(): List<String> {
    val lines = text.trim().lines().map(String::trim)
    return lines.filterIndexed { i, line ->
        line.isNotEmpty() || i > 0 && lines[i - 1].isNotEmpty()
    }
}

@Stable
private class Following {
    /** The list moves because of a line, not of a finger. */
    var moves by mutableStateOf(false)

    /** Someone reads elsewhere. */
    var left by mutableStateOf(false)
}

@Composable
private fun Follow(following: Following, list: LazyListState, now: IntState, style: TextStyle) {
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
    LaunchedEffect(following, style) {
        var first = true
        snapshotFlow {
            // A narrower page breaks the lines elsewhere.
            val size = list.layoutInfo.viewportSize
            Triple(now.intValue.coerceAtLeast(0), following.left, size)
        }
            .collectLatest { (line, left, size) ->
                if (left || size.height == 0) return@collectLatest
                following.moves = true
                try {
                    list.show(line, size.height, atOnce = first)
                } finally {
                    following.moves = false
                }
                first = false
            }
    }
}

/** How far down the line that is sung stays, as a part of the height. */
private const val SUNG = 0.35f

private suspend fun LazyListState.show(line: Int, height: Int, atOnce: Boolean) {
    val wanted = height * SUNG
    val there = layoutInfo.visibleItemsInfo.find { it.index == line }
    when {
        atOnce -> scrollToItem(line, -wanted.toInt())
        there == null -> animateScrollToItem(line, -wanted.toInt())
        else -> animateScrollBy(there.offset - wanted, spring(stiffness = 180f))
    }
}
