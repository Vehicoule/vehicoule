package org.vehicoule.app.player

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.api.Item
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Online
import org.vehicoule.api.Player
import org.vehicoule.app.pictures.BlurredCover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.lyrics_close
import org.vehicoule.app.shell.Above
import org.vehicoule.app.shell.Named
import org.vehicoule.app.shell.Side
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.VehicouleTheme
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.close
import org.vehicoule.design.res.lyrics

/**
 * The lyrics of [item], which plays: whether they are [on], and what was [found], null until it is
 * known.
 */
internal class Sung(
    val item: Item?,
    val on: Boolean,
    val found: Answer<Lyrics>?,
    /** Its sheet is open. */
    val corrects: Boolean,
    val again: () -> Unit,
    val onChange: (Boolean) -> Unit,
    val onCorrect: (Boolean) -> Unit,
    /** How much later the user wants them: known at once, however long it takes to be done. */
    val laterMs: Long,
    val onLater: (Long) -> Unit,
    /** That is done. */
    val onMoved: (Lyrics) -> Unit,
    /** They come from a file of the user: none of the versions is theirs. */
    val own: Boolean,
    /** The user took others, their own or another version. */
    val onFound: (lyrics: Lyrics, own: Boolean) -> Unit,
) {
    val lyrics
        get() = (found as? Answer.Ok)?.value
}

/** They are only asked for once they are shown. */
@Composable
internal fun rememberSung(
    online: Online,
    item: Item?,
    on: Boolean,
    onChange: (Boolean) -> Unit,
): Sung {
    var found by remember(item?.id) { mutableStateOf<Answer<Lyrics>?>(null) }
    var corrects by remember(item?.id) { mutableStateOf(false) }
    var later by remember(item?.id) { mutableStateOf<Long?>(null) }
    var own by remember(item?.id) { mutableStateOf(false) }
    var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(item?.id, on, turn) {
        if (!on || item == null || found is Answer.Ok) return@LaunchedEffect
        found = null
        val answer = online.lyrics(item)
        // The user may have given theirs meanwhile.
        if (found == null) found = answer
    }
    val change by rememberUpdatedState(onChange)
    return remember(item, on, found, corrects, later, own) {
        Sung(
            item,
            on,
            found,
            corrects && on,
            { turn++ },
            { change(it) },
            { corrects = it },
            later ?: ((found as? Answer.Ok)?.value as? Lyrics.Synced)?.laterMs ?: 0,
            { later = it },
            { found = Answer.Ok(it) },
            own,
            { lyrics, file ->
                found = Answer.Ok(lyrics)
                own = file
                later = null
            },
        )
    }
}

/**
 * On a wide window they take the middle, on the colours of the cover, and the player does not move.
 * What corrects them is beside them, or under them in a narrow page: its effect is seen at once.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LyricsPage(sung: Sung, player: Player, modifier: Modifier) =
    VehicouleTheme(dark = true) {
        Surface(modifier) {
            val state by player.state.collectAsState()
            Crossfade(sung.item?.cover) { Shaded(it) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val beside = maxWidth >= 720.dp
                val half = maxHeight / 2
                SungLines(
                    sung,
                    state.clock,
                    player,
                    rememberLazyListState(),
                    linesStyle(large = true),
                    PaddingValues(horizontal = 56.dp, vertical = 24.dp),
                    Modifier.padding(
                            top = Above,
                            end = if (sung.corrects && beside) CorrectWidth + Side else 0.dp,
                            bottom = if (sung.corrects && !beside) half else 0.dp,
                        )
                        .align(Alignment.TopCenter)
                        .widthIn(max = 840.dp)
                        .fillMaxSize(),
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
                Row(
                    Modifier.align(Alignment.TopEnd).padding(horizontal = Side, vertical = 8.dp),
                    Arrangement.spacedBy(Joined.space),
                ) {
                    LyricsTools(sung)
                }
                if (sung.corrects)
                    CorrectBeside(
                        sung,
                        if (beside)
                            Modifier.align(Alignment.TopEnd)
                                .padding(top = Above, end = Side, bottom = Side)
                                .width(CorrectWidth)
                        else
                            Modifier.align(Alignment.BottomCenter)
                                .padding(start = Side, end = Side, bottom = Side)
                                .height(half - Side)
                                .fillMaxWidth(),
                    )
            }
        }
    }

@Composable
private fun Shaded(cover: Cover?) =
    BlurredCover(
        cover,
        Modifier.fillMaxSize().drawWithContent {
            drawContent()
            drawRect(Color.Black, alpha = LyricsShade)
        },
    )

private val CorrectWidth = 344.dp
