package org.vehicoule.app.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Lyrics
import org.vehicoule.api.LyricsVersion
import org.vehicoule.api.Problem
import org.vehicoule.api.TextSize
import org.vehicoule.app.browse.Less
import org.vehicoule.app.lists.Choice
import org.vehicoule.app.lists.Choices
import org.vehicoule.app.lists.Loading
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.tenths
import org.vehicoule.app.lists.wholeTime
import org.vehicoule.app.lists.words
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.lyrics_correct
import org.vehicoule.app.res.lyrics_file
import org.vehicoule.app.res.lyrics_file_lrc
import org.vehicoule.app.res.lyrics_later
import org.vehicoule.app.res.lyrics_look
import org.vehicoule.app.res.lyrics_moved
import org.vehicoule.app.res.lyrics_moved_why
import org.vehicoule.app.res.lyrics_no_version
import org.vehicoule.app.res.lyrics_size
import org.vehicoule.app.res.lyrics_sooner
import org.vehicoule.app.res.lyrics_timed
import org.vehicoule.app.res.lyrics_untimed
import org.vehicoule.app.res.lyrics_versions
import org.vehicoule.app.res.point
import org.vehicoule.app.res.seconds
import org.vehicoule.app.res.size_large
import org.vehicoule.app.res.size_medium
import org.vehicoule.app.res.size_small
import org.vehicoule.app.settings.Act
import org.vehicoule.app.settings.Panel
import org.vehicoule.app.shell.Named
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.add
import org.vehicoule.design.res.check
import org.vehicoule.design.res.edit
import org.vehicoule.design.res.minus
import org.vehicoule.design.res.text_size

/** As the user wants it. [large] where they have a whole page. */
@Composable
internal fun linesStyle(large: Boolean): TextStyle {
    val values by LocalActions.current.settings.values.collectAsState()
    val type = MaterialTheme.typography
    return when (values.lyricsSize) {
        TextSize.SMALL -> if (large) type.headlineMediumEmphasized else type.titleLargeEmphasized
        TextSize.MEDIUM -> if (large) type.displaySmallEmphasized else type.headlineMediumEmphasized
        TextSize.LARGE -> if (large) type.displayMediumEmphasized else type.displaySmallEmphasized
    }
}

/** The size of the lines, when there are some, and what corrects them. For a row. */
@Composable
internal fun LyricsTools(sung: Sung) {
    val sized = sung.lyrics.let { it is Lyrics.Synced || it is Lyrics.Plain }
    if (sized) SizeTool()
    Tool(
        if (sized) 1 else 0,
        if (sized) 2 else 1,
        Design.drawable.edit,
        stringResource(Res.string.lyrics_correct),
    ) {
        sung.onCorrect(!sung.corrects)
    }
}

@Composable
private fun SizeTool() {
    val actions = LocalActions.current
    val values by actions.settings.values.collectAsState()
    var open by remember { mutableStateOf(false) }
    val name = stringResource(Res.string.lyrics_size)
    // Its menu is on its own edge.
    Box {
        Tool(0, 2, Design.drawable.text_size, name) { open = true }
        if (open)
            Choices(
                listOf(
                    TextSize.entries.map {
                        val size =
                            when (it) {
                                TextSize.SMALL -> Res.string.size_small
                                TextSize.MEDIUM -> Res.string.size_medium
                                TextSize.LARGE -> Res.string.size_large
                            }
                        Choice(stringResource(size), chosen = values.lyricsSize == it) {
                            actions.set { copy(lyricsSize = it) }
                        }
                    },
                ),
                { open = false },
                name,
                clear = true,
            )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Tool(
    index: Int,
    count: Int,
    icon: DrawableResource,
    name: String,
    colors: IconButtonColors = Quiet.icon,
    onClick: () -> Unit,
) =
    Named(name, under = true) {
        FilledTonalIconButton(
            onClick,
            Joined.icon(index, count),
            Modifier.minimumInteractiveComponentSize().size(52.dp, 40.dp),
            colors = colors,
        ) {
            Icon(painterResource(icon), it)
        }
    }

/** Both ways to have some when none was found. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Look(sung: Sung) {
    val corrections = LocalActions.current.corrections
    val item = sung.item ?: return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Joined.space, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(Joined.space),
    ) {
        Button({ sung.onCorrect(true) }, Joined.button(0, 2)) {
            Text(stringResource(Res.string.lyrics_look))
        }
        FilledTonalButton(
            { corrections.open(item) { sung.onFound(it, true) } },
            Joined.button(1, 2),
            colors = Quiet.button,
        ) {
            Text(stringResource(Res.string.lyrics_file))
        }
    }
}

/** On a phone, or in a small window. The sheet leaves the lines above it in full light. */
@Composable
internal fun CorrectLyrics(sung: Sung) {
    val item = sung.item ?: return
    val corrections = LocalActions.current.corrections
    Panel(
        stringResource(Res.string.lyrics_correct),
        { sung.onCorrect(false) },
        null,
        listOf(
            Act(stringResource(Res.string.lyrics_file_lrc)) {
                corrections.open(item) { sung.onFound(it, true) }
            },
        ),
        clear = true,
    ) {
        Corrected(sung, item, MaterialTheme.colorScheme.surfaceContainer)
    }
}

/** On a page of lyrics. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CorrectBeside(sung: Sung, modifier: Modifier) {
    val item = sung.item ?: return
    val corrections = LocalActions.current.corrections
    val raised = MaterialTheme.colorScheme.surface
    Surface(
        modifier,
        MaterialTheme.shapes.extraLarge,
        MaterialTheme.colorScheme.surfaceContainer,
    ) {
        // All of it moves: large text leaves no room between two fixed ends.
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(Res.string.lyrics_correct),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Corrected(sung, item, raised)
            FilledTonalButton(
                { corrections.open(item) { sung.onFound(it, true) } },
                Controls.button(),
                Modifier.fillMaxWidth(),
                colors = Quiet.button.copy(containerColor = raised),
            ) {
                Text(stringResource(Res.string.lyrics_file_lrc))
            }
        }
    }
}

/**
 * Moves the lines in time, and offers the other versions. What can be touched is [raised]: what is
 * beside the lines is as grey as quiet buttons.
 */
@Composable
private fun Corrected(sung: Sung, item: Item, raised: Color) {
    val corrections = LocalActions.current.corrections
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sung.lyrics is Lyrics.Synced)
            Moved(sung.laterMs, raised) {
                sung.onLater(it)
                corrections.move(item, it, sung.onMoved)
            }
        Versions(item, sung.own, raised) {
            corrections.choose(item, it) { lyrics -> sung.onFound(lyrics, false) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Moved(laterMs: Long, raised: Color, onChange: (Long) -> Unit) =
    FlowRow(
        Modifier.fillMaxWidth(),
        Arrangement.spacedBy(16.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        // Large text has no room for both in one line.
        val large = LocalDensity.current.fontScale > 1.3f
        Column(if (large) Modifier.fillMaxWidth() else Modifier.weight(1f)) {
            Text(
                stringResource(Res.string.lyrics_moved),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(Res.string.lyrics_moved_why),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val colors = Quiet.icon.copy(containerColor = raised)
            Tool(0, 1, Design.drawable.minus, stringResource(Res.string.lyrics_sooner), colors) {
                onChange((laterMs - HALF).coerceAtLeast(-MOST))
            }
            val (whole, tenth) = tenths(abs(laterMs), 1_000)
            val sign = if (laterMs > 0) "+" else if (laterMs < 0) "\u2212" else ""
            Text(
                stringResource(
                    Res.string.seconds,
                    "$sign$whole${stringResource(Res.string.point)}$tenth",
                ),
                Modifier.widthIn(min = 72.dp).padding(horizontal = 4.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
            )
            Tool(0, 1, Design.drawable.add, stringResource(Res.string.lyrics_later), colors) {
                onChange((laterMs + HALF).coerceAtMost(MOST))
            }
        }
    }

private const val HALF = 500L

/** As far as the engine goes. */
private const val MOST = 60_000L

@Composable
private fun Versions(
    item: Item,
    own: Boolean,
    raised: Color,
    onChoose: (LyricsVersion) -> Unit,
) {
    val corrections = LocalActions.current.corrections
    var versions by remember(item.id) { mutableStateOf<Answer<List<LyricsVersion>>?>(null) }
    var chosen by remember(item.id) { mutableStateOf<LyricsVersion?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(item.id, turn) {
        versions = null
        versions = corrections.versions(item)
    }
    Text(
        stringResource(Res.string.lyrics_versions),
        Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
    when (val found = versions) {
        null -> Loading()
        is Answer.Failed ->
            if (found.problem == Problem.NOT_FOUND)
                Text(
                    stringResource(Res.string.lyrics_no_version),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            else Less(words(found.problem), Modifier) { turn++ }
        is Answer.Ok ->
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                for ((i, version) in found.value.withIndex()) Version(
                    version,
                    item,
                    !own && (chosen?.let { it == version } ?: version.current),
                    raised,
                    ListItemDefaults.segmentedShapes(i, found.value.size),
                ) {
                    chosen = version
                    onChoose(version)
                }
            }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Version(
    version: LyricsVersion,
    item: Item,
    chosen: Boolean,
    raised: Color,
    shapes: ListItemShapes,
    onClick: () -> Unit,
) {
    val timed =
        stringResource(if (version.synced) Res.string.lyrics_timed else Res.string.lyrics_untimed)
    val by =
        version.creators.joinToString(", ").takeIf { names ->
            names.isNotEmpty() && version.creators != item.creators.map { it.name }
        }
    SegmentedListItem(
        chosen,
        onClick,
        shapes,
        trailingContent =
            if (chosen) ({ Icon(painterResource(Design.drawable.check), null) }) else null,
        supportingContent = {
            Text(listOfNotNull(by, version.durationMs?.let { wholeTime(it) }, timed).joinToString())
        },
        colors = ListItemDefaults.segmentedColors(containerColor = raised),
    ) {
        Text(version.title)
    }
}
