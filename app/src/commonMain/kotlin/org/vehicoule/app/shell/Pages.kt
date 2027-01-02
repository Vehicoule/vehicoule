package org.vehicoule.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.lists.BarHeight
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.back
import org.vehicoule.design.Controls
import org.vehicoule.design.SheetShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.trim

/**
 * [wide]: a sidebar or a rail, no bar. [narrow]: most phones, or large text: a universe with
 * sections has its name alone. [tight]: no icon fits beside the shortest name either. [bar] is the
 * height of the window's own buttons, which only a computer has.
 */
internal data class Frame(
    val wide: Boolean,
    val narrow: Boolean,
    val tight: Boolean,
    val bar: Dp,
)

/** The margin of a page on a computer. */
internal val Side = 24.dp

/** How far a row goes beyond what stands around it: the ink of the one that plays. */
private val Beyond = 8.dp

@Composable internal fun pageMargin() = if (LocalFrame.current.wide) Side else 16.dp

/** Titles, covers and blocks. A list has no margin of its own: large images fill its width. */
@Composable internal fun Modifier.margin() = padding(horizontal = pageMargin())

/** Wider, a computer would put a switch too far from its name. */
internal val BlockWidth = 720.dp

/** What stands on a page as a block: doors, joined buttons, rows that set something. */
@Composable internal fun Modifier.block() = margin().widthIn(max = BlockWidth).fillMaxWidth()

@Composable internal fun Modifier.rowMargin() = padding(horizontal = pageMargin() - Beyond)

/** Of the controls above the pages of a computer. */
internal val Above = 64.dp

internal val LocalFrame = compositionLocalOf { Frame(false, false, false, 0.dp) }

/** A page opened over a tab, with its [title] in the official bar on a phone. */
@Composable
internal fun OpenedPage(
    places: Places,
    title: String,
    list: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val frame = LocalFrame.current
    if (frame.wide) PageList(places, title, list = list, content = content)
    else
        Titled(title, { places.close() }, frame.bar) { inside ->
            PageList(places, null, inside, list, content)
        }
}

/** A tab without an image: on a phone, its sheet starts under the bar that all of them share. */
@Composable
internal fun UnderBar(content: @Composable () -> Unit) {
    if (LocalFrame.current.wide) return content()
    val top = BarHeight + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceDim)
            .padding(top = top)
            .sheet(),
    ) {
        content()
    }
}

@Composable
internal fun BackToTop(places: Places, list: LazyListState) {
    val before = remember { places.toTop }
    LaunchedEffect(places.toTop) { if (places.toTop != before) list.animateScrollToItem(0) }
}

/** The list that every page is. The current tab, touched again, brings it back to its top. */
@Composable
internal fun PageList(
    places: Places,
    title: String?,
    inside: PaddingValues = PaddingValues(top = 24.dp, bottom = 24.dp),
    list: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    BackToTop(places, list)
    val wide = LocalFrame.current.wide
    LazyColumn(
        Modifier.fillMaxSize()
            // Under the controls, which are on the page too.
            .padding(top = if (wide) Above else 0.dp)
            .background(MaterialTheme.colorScheme.surface),
        list,
        inside,
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        if (title != null)
            item("title") {
                Text(
                    title,
                    Modifier.margin().padding(bottom = 18.dp).semantics { heading() },
                    overflow = TextOverflow.Ellipsis,
                    // One word is made smaller rather than cut in two.
                    autoSize =
                        TextAutoSize.StepBased(
                            maxFontSize = MaterialTheme.typography.displaySmall.fontSize,
                        ),
                    maxLines = if (' ' in title) 2 else 1,
                    style = MaterialTheme.typography.displaySmall,
                )
            }
        content()
    }
}

/** The page of a phone, under its controls: white, with our curve at its top. */
@Composable
internal fun Modifier.sheet() =
    trim(SheetShape, MaterialTheme.colorScheme.surfaceDim)
        .background(MaterialTheme.colorScheme.surface)

/** At the start of the official bars of a phone, on the grey or over an image. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackButton(onBack: () -> Unit) =
    Named(
        stringResource(Res.string.back),
        under = true,
        modifier = Modifier.padding(start = 8.dp, end = 4.dp),
    ) {
        FilledTonalIconButton(onBack, Controls.icon, colors = aboveColors()) {
            Icon(painterResource(Design.drawable.back), it)
        }
    }

/** What a page says when it has nothing to show. */
internal fun LazyListScope.nothing(
    icon: DrawableResource,
    /** What can be done about it. */
    then: (@Composable () -> Unit)? = null,
    why: @Composable () -> String,
) =
    item("nothing") {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 72.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterHorizontally,
        ) {
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(painterResource(icon), null, Modifier.size(48.dp), quiet)
            Text(
                why(),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                quiet,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
            )
            then?.invoke()
        }
    }

/** As on the boards of the phone: the title on grey, the page on a white sheet under it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Titled(
    title: String,
    onBack: () -> Unit,
    bar: Dp = 0.dp,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val grey = MaterialTheme.colorScheme.surfaceDim
    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                { Text(title, overflow = TextOverflow.Ellipsis, maxLines = 2) },
                Modifier.background(grey).padding(top = bar),
                navigationIcon = { BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(grey, scrolledContainerColor = grey),
                scrollBehavior = scroll,
            )
        },
        containerColor = grey,
    ) { inside ->
        Box(
            Modifier.fillMaxSize().padding(top = inside.calculateTopPadding()).sheet(),
        ) {
            content(PaddingValues(top = 24.dp, bottom = inside.calculateBottomPadding() + 24.dp))
        }
    }
}

/** Rows that stand on the page as grey blocks. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun blockColors() =
    with(MaterialTheme.colorScheme) {
        ListItemDefaults.segmentedColors(
            containerColor = surfaceContainer,
            selectedContainerColor = surfaceContainer,
            selectedContentColor = onSurface,
            selectedSupportingContentColor = onSurfaceVariant,
            selectedLeadingContentColor = onSurfaceVariant,
            selectedTrailingContentColor = onSurface,
        )
    }
