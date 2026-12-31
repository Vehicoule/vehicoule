package org.vehicoule.app.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Clock
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.next
import org.vehicoule.app.res.play
import org.vehicoule.app.res.position
import org.vehicoule.app.res.previous
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlayProgress
import org.vehicoule.design.PlaySize
import org.vehicoule.design.Quiet
import org.vehicoule.design.SeekBar
import org.vehicoule.design.rememberCoverCut
import org.vehicoule.design.rememberPlayCorner
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.next
import org.vehicoule.design.res.previous

private const val LENGTH_MS = 244_000L

/** A clock like the engine's, and no sound. */
private class Playback {
    var clock by mutableStateOf(Clock(102_000, speed = 1f))
        private set

    val playing
        get() = clock.speed != 0f

    fun position() = (clock.now() % LENGTH_MS) / LENGTH_MS.toFloat()

    fun play(on: Boolean) {
        clock = Clock(clock.now(), speed = if (on) 1f else 0f)
    }

    fun seek(part: Float) {
        clock = Clock((part * LENGTH_MS).toLong(), speed = clock.speed)
    }
}

internal fun LazyListScope.ours() {
    sample("SeekBar = Slider + LinearWavyProgressIndicator") {
        val playback = remember { Playback() }
        SeekBar(
            playback::position,
            playback.playing,
            playback::seek,
            stringResource(Res.string.position),
            Modifier.widthIn(max = 420.dp),
        )
    }
    sample("PlayButton = FilledIconToggleButton") {
        val playback = remember { Playback() }
        Side {
            for (size in PlaySize.entries) {
                Play(playback, size)
            }
        }
    }
    sample("PlayProgress") {
        val playback = remember { Playback() }
        val corner = rememberPlayCorner(playback.playing, PlaySize.MEDIUM)
        PlayProgress(corner, playback.playing, playback::position) {
            PlayButton(playback.playing, playback::play, stringResource(Res.string.play), corner)
        }
    }
    sample("CoverCut") { CutCover() }
}

@Composable
private fun Play(playback: Playback, size: PlaySize) =
    PlayButton(
        playback.playing,
        playback::play,
        stringResource(Res.string.play),
        rememberPlayCorner(playback.playing, size),
    )

@Composable
private fun CutCover() {
    val playback = remember { Playback() }
    val corner = rememberPlayCorner(playback.playing, PlaySize.LARGE)
    // Half of the play button hangs below the cover.
    Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().height(300.dp)) {
        Cover(
            "zero",
            Modifier.fillMaxWidth()
                .height(252.dp)
                .clip(rememberCoverCut(corner, end = 16.dp, top = 32.dp)),
        )
        Skip(
            Modifier.align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 128.dp)
                .height(40.dp),
        )
        PlayButton(
            playback.playing,
            playback::play,
            stringResource(Res.string.play),
            corner,
            Modifier.align(Alignment.BottomEnd).padding(end = 16.dp),
        )
    }
}

/** Two official buttons joined the official way. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Skip(modifier: Modifier) =
    Row(modifier, Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        FilledTonalIconButton(
            {},
            IconButtonShapes(
                ButtonGroupDefaults.connectedLeadingButtonShape,
                ButtonGroupDefaults.connectedLeadingButtonPressShape,
            ),
            Modifier.weight(1f).fillMaxHeight(),
            colors = Quiet.icon,
        ) {
            Icon(painterResource(Design.drawable.previous), stringResource(Res.string.previous))
        }
        FilledTonalIconButton(
            {},
            IconButtonShapes(
                ButtonGroupDefaults.connectedTrailingButtonShape,
                ButtonGroupDefaults.connectedTrailingButtonPressShape,
            ),
            Modifier.weight(1f).fillMaxHeight(),
            colors = Quiet.icon,
        ) {
            Icon(painterResource(Design.drawable.next), stringResource(Res.string.next))
        }
    }
