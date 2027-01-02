package org.vehicoule.app.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.more
import org.vehicoule.app.res.play
import org.vehicoule.app.res.search
import org.vehicoule.app.shell.Above
import org.vehicoule.app.shell.BackButton
import org.vehicoule.app.shell.BackToTop
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.LocalOverImage
import org.vehicoule.app.shell.Opened
import org.vehicoule.app.shell.Tool
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.SheetShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.more
import org.vehicoule.design.res.pause
import org.vehicoule.design.res.play
import org.vehicoule.design.res.search

/**
 * An album, a playlist or a person: its image, and on a phone its own bar, which takes the title
 * and a small play button once the image has gone. [page] is the text of its [Opened].
 */
@Composable
internal fun DetailPage(
    page: String,
    headline: Headline,
    playing: Boolean,
    onPlay: (Boolean) -> Unit,
    actions: @Composable () -> Unit,
    menu: @Composable (Open?, (Open?) -> Unit) -> Unit,
    /** Whether there is something to play. */
    playable: Boolean = true,
    content: LazyListScope.() -> Unit,
) =
    ImagePage(
        page,
        headline,
        playing,
        onPlay,
        actions,
        { past -> Bar(headline.title, past, playing, onPlay, playable, menu) },
        playable,
        content,
    )

/**
 * A large image that scrolls away. Once it has passed the controls, the plain band of the other
 * pages is back. [bar] is over the top of it on a phone.
 */
@Composable
internal fun ImagePage(
    page: String,
    headline: Headline,
    playing: Boolean,
    onPlay: (Boolean) -> Unit,
    actions: @Composable (() -> Unit)? = null,
    bar: @Composable (past: Boolean) -> Unit = {},
    playable: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val frame = LocalFrame.current
    val places = LocalActions.current.places
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val top = if (frame.wide) Above else BarHeight + status
    val list = rememberLazyListState()
    BackToTop(places, list)
    // Kept: a page opened again knows at once whether its image is still under the controls.
    var edge by rememberSaveable { mutableIntStateOf(0) }
    val passed =
        with(LocalDensity.current) { rememberPassed(list, { edge }, top.toPx(), 64.dp.toPx()) }
    val past by remember(passed) { derivedStateOf { passed() > 0.5f } }
    LaunchedEffect(page, past) { places.showImage(page, !past) }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        // A square on a phone: the whole cover is seen.
        val height =
            if (frame.wide) top + 256.dp else (maxWidth + 8.dp).coerceAtMost(maxHeight * 0.6f)
        val large = frame.wide && maxWidth >= 600.dp
        LazyColumn(
            Modifier.fillMaxSize(),
            list,
            PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            item("head") {
                Head(
                    headline,
                    playing,
                    onPlay,
                    height,
                    top,
                    { edge = it },
                    actions,
                    large,
                    playable,
                )
            }
            content()
        }
        Band(top, passed)
        if (!frame.wide) bar(past)
    }
}

/** Of the official bar of a phone. */
internal val BarHeight = 64.dp

/** From 0, the image is there, to 1, it has gone under the controls. Read when drawing. */
@Composable
private fun rememberPassed(
    list: LazyListState,
    edge: () -> Int,
    top: Float,
    over: Float,
): () -> Float =
    remember(list, top, over) {
        {
            when {
                list.firstVisibleItemIndex > 0 -> 1f
                edge() == 0 -> 0f
                else -> {
                    val left = edge() - list.firstVisibleItemScrollOffset - top
                    (1 - left / over).coerceIn(0f, 1f)
                }
            }
        }
    }

/** What is behind the controls and our curve under it, as strong as [passed] says. */
@Composable
private fun Band(height: Dp, passed: () -> Float) {
    val ground =
        with(MaterialTheme.colorScheme) { if (LocalFrame.current.wide) surface else surfaceDim }
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val top = height.toPx()
            val under = Size(size.width, 64.dp.toPx())
            val corners =
                Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, under))
                    addOutline(SheetShape.createOutline(under, layoutDirection, this@drawWithCache))
                    translate(Offset(0f, top))
                }
            onDrawBehind {
                val alpha = passed()
                if (alpha > 0f) {
                    drawRect(ground, size = Size(size.width, top), alpha = alpha)
                    drawPath(corners, ground, alpha)
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Bar(
    title: String,
    past: Boolean,
    playing: Boolean,
    onPlay: (Boolean) -> Unit,
    playable: Boolean,
    menu: @Composable (Open?, (Open?) -> Unit) -> Unit,
) {
    val places = LocalActions.current.places
    CompositionLocalProvider(LocalOverImage provides !past) {
        TopAppBar(
            {
                if (past)
                    Text(
                        title,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        style = MaterialTheme.typography.titleLarge,
                    )
            },
            navigationIcon = { BackButton { places.close() } },
            actions = {
                if (past) SmallPlay(playing, onPlay, playable)
                Row(
                    Modifier.padding(start = 8.dp, end = 12.dp),
                    Arrangement.spacedBy(Joined.space),
                ) {
                    Tool(0, Design.drawable.search, Res.string.search) { places.seek() }
                    Box {
                        var open by remember { mutableStateOf<Open?>(null) }
                        Tool(1, Design.drawable.more, Res.string.more) { open = Open.MENU }
                        menu(open) { open = it }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(Color.Transparent),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SmallPlay(playing: Boolean, onPlay: (Boolean) -> Unit, enabled: Boolean) =
    with(MaterialTheme.colorScheme) {
        FilledIconToggleButton(
            playing,
            onPlay,
            Controls.toggle,
            enabled = enabled,
            colors =
                IconButtonDefaults.filledIconToggleButtonColors(
                    containerColor = primary,
                    contentColor = onPrimary,
                    checkedContainerColor = primary,
                    checkedContentColor = onPrimary,
                ),
        ) {
            Icon(
                painterResource(if (playing) Design.drawable.pause else Design.drawable.play),
                stringResource(Res.string.play),
                Modifier.size(24.dp),
            )
        }
    }
