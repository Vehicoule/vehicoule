package org.vehicoule.app.catalog

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.back
import org.vehicoule.app.res.catalog
import org.vehicoule.app.res.family_bars
import org.vehicoule.app.res.family_buttons
import org.vehicoule.app.res.family_colors
import org.vehicoule.app.res.family_fields
import org.vehicoule.app.res.family_groups
import org.vehicoule.app.res.family_icons
import org.vehicoule.app.res.family_images
import org.vehicoule.app.res.family_menus
import org.vehicoule.app.res.family_ours
import org.vehicoule.app.res.family_progress
import org.vehicoule.app.res.family_rows
import org.vehicoule.app.res.family_texts
import org.vehicoule.app.res.mark_m3
import org.vehicoule.app.res.mark_m3e
import org.vehicoule.app.res.mark_ours
import org.vehicoule.design.Controls
import org.vehicoule.design.PaneShape
import org.vehicoule.design.SheetShape
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.trim

private class Family(
    val name: StringResource,
    val icon: DrawableResource,
    val samples: LazyListScope.() -> Unit,
)

private val families =
    listOf(
        Family(Res.string.family_colors, Res.drawable.family_colors) { colors() },
        Family(Res.string.family_texts, Res.drawable.family_texts) { texts() },
        Family(Res.string.family_icons, Res.drawable.family_icons) { icons() },
        Family(Res.string.family_buttons, Res.drawable.family_buttons) {
            buttons()
            iconButtons()
        },
        Family(Res.string.family_groups, Res.drawable.family_groups) { groups() },
        Family(Res.string.family_rows, Res.drawable.family_rows) { rows() },
        Family(Res.string.family_bars, Res.drawable.family_bars) { bars() },
        Family(Res.string.family_fields, Res.drawable.family_fields) { fields() },
        Family(Res.string.family_progress, Res.drawable.family_progress) { progress() },
        Family(Res.string.family_menus, Res.drawable.family_menus) { menus() },
        Family(Res.string.family_images, Res.drawable.family_images) { images() },
        Family(Res.string.family_ours, Res.drawable.family_ours) { ours() },
    )

/**
 * Every official component we use, under its official name, with our colours and fonts, and our few
 * own parts apart from them. Not a screen of the app: it goes away with the test page.
 *
 * On a phone each family is its own page: [chosen] is null on their list, and [onOpen] opens one.
 * [bar] is the height of the window's own buttons.
 */
@Composable
fun Catalog(chosen: Int?, onOpen: (Int) -> Unit, onBack: () -> Unit, bar: Dp = 0.dp) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 600.dp) Wide(chosen ?: 0, onBack, bar)
        else if (chosen == null) Index(onOpen, onBack, bar) else Page(families[chosen], onBack, bar)
    }
}

/** As on the boards of the Mac: a grey window, and the page on a white sheet laid on it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Wide(first: Int, onBack: () -> Unit, bar: Dp) {
    var chosen by rememberSaveable { mutableIntStateOf(first) }
    Surface(color = MaterialTheme.colorScheme.surfaceDim) {
        Row {
            Sidebar(chosen, { chosen = it }, bar)
            Box(
                Modifier.fillMaxSize()
                    .padding(top = 8.dp, end = 8.dp, bottom = 8.dp)
                    .trim(PaneShape, MaterialTheme.colorScheme.surfaceDim)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                AnimatedContent(
                    chosen,
                    transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
                ) { shown ->
                    // Its own list for each family, or it would open where the last one was left.
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(28.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        item {
                            // The arrow itself is on the edge of the text, not its touch area.
                            Row(
                                Modifier.offset(x = (-16).dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onBack, Controls.icon) {
                                    Icon(
                                        painterResource(Design.drawable.back),
                                        stringResource(Res.string.back),
                                    )
                                }
                                Text(
                                    stringResource(families[shown].name),
                                    style = MaterialTheme.typography.displaySmall,
                                )
                            }
                        }
                        families[shown].samples(this)
                    }
                }
            }
        }
    }
}

/** As on the boards: lines as wide as the bar, close to each other, with the same margin around. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Sidebar(chosen: Int, onChoose: (Int) -> Unit, bar: Dp) =
    LazyColumn(
        Modifier.width(232.dp),
        contentPadding = PaddingValues(12.dp, bar + 4.dp, 12.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(families.size) { i ->
            ListItem(
                selected = i == chosen,
                onClick = { onChoose(i) },
                modifier = Modifier.heightIn(min = 44.dp).semantics { role = Role.Tab },
                leadingContent = {
                    Icon(painterResource(families[i].icon), null)
                },
                shapes = Controls.line,
                colors =
                    ListItemDefaults.colors(
                        containerColor = Color.Transparent,
                        leadingContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) {
                Text(
                    stringResource(families[i].name),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Index(onChoose: (Int) -> Unit, onBack: () -> Unit, bar: Dp) =
    Titled(stringResource(Res.string.catalog), onBack, bar) { inside ->
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = inside,
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            items(families.size) { i ->
                SegmentedListItem(
                    { onChoose(i) },
                    ListItemDefaults.segmentedShapes(i, families.size),
                    leadingContent = { Icon(painterResource(families[i].icon), null) },
                    colors = blockColors(),
                ) {
                    Text(stringResource(families[i].name))
                }
            }
        }
    }

@Composable
private fun Page(family: Family, onBack: () -> Unit, bar: Dp) =
    Titled(stringResource(family.name), onBack, bar) { inside ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    16.dp,
                    inside.calculateTopPadding(),
                    16.dp,
                    inside.calculateBottomPadding(),
                ),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            family.samples(this)
        }
    }

/** As on the boards of the phone: the title on grey, the page on a white sheet under it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Titled(
    title: String,
    onBack: () -> Unit,
    bar: Dp,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val grey = MaterialTheme.colorScheme.surfaceDim
    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                { Text(title) },
                Modifier.background(grey).padding(top = bar),
                navigationIcon = {
                    IconButton(onBack, Controls.icon) {
                        Icon(
                            painterResource(Design.drawable.back),
                            stringResource(Res.string.back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(grey, scrolledContainerColor = grey),
                scrollBehavior = scroll,
            )
        },
        containerColor = grey,
    ) { inside ->
        Box(
            Modifier.fillMaxSize()
                .padding(top = inside.calculateTopPadding())
                .trim(SheetShape, grey)
                .background(MaterialTheme.colorScheme.surface),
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
        )
    }

/** What a component is, said on the page: nobody has to guess. */
internal enum class Mark(val text: StringResource) {
    M3E(Res.string.mark_m3e),

    /** Official, and Material 3 Expressive has no other version of it. */
    M3(Res.string.mark_m3),
    OURS(Res.string.mark_ours),
}

/** One component under its official [name], in the code of Material 3. */
internal fun LazyListScope.sample(
    name: String,
    mark: Mark? = Mark.M3E,
    content: @Composable () -> Unit,
) =
    item(name) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    Modifier.weight(1f, fill = false),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                if (mark != null) {
                    val official = mark == Mark.M3E
                    val colors = MaterialTheme.colorScheme
                    Badge(
                        Modifier.padding(start = 8.dp),
                        if (official) colors.primary else colors.surfaceContainerHighest,
                        if (official) colors.onPrimary else colors.onSurface,
                    ) {
                        Text(stringResource(mark.text))
                    }
                }
            }
            content()
        }
    }

/** Several states of one component, side by side. */
@Composable
internal fun Side(content: @Composable () -> Unit) =
    FlowRow(
        Modifier.fillMaxWidth(),
        Arrangement.spacedBy(12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        content()
    }
