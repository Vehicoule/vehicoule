package org.vehicoule.app.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back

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
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints {
            if (maxWidth >= 600.dp) Wide(chosen ?: 0, onBack, bar)
            else if (chosen == null) Index(onOpen, onBack, bar)
            else Page(families[chosen], onBack, bar)
        }
    }
}

/** As on the boards of the Mac: a grey window, and the page on a white sheet laid on it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Wide(first: Int, onBack: () -> Unit, bar: Dp) {
    var chosen by rememberSaveable { mutableIntStateOf(first) }
    Surface(color = MaterialTheme.colorScheme.surfaceDim) {
        Row {
            WideNavigationRail(
                state = rememberWideNavigationRailState(WideNavigationRailValue.Expanded),
                colors = WideNavigationRailDefaults.colors(MaterialTheme.colorScheme.surfaceDim),
                contentPadding = PaddingValues(top = bar),
            ) {
                families.forEachIndexed { i, family ->
                    WideNavigationRailItem(
                        i == chosen,
                        { chosen = i },
                        { Icon(painterResource(family.icon), null) },
                        { Text(stringResource(family.name)) },
                        railExpanded = true,
                    )
                }
            }
            Surface(
                Modifier.fillMaxSize().padding(top = 8.dp, end = 8.dp, bottom = 8.dp),
                MaterialTheme.shapes.extraLarge,
            ) {
                // A new list for each family, or it would open where the last one was left.
                key(chosen) {
                    LazyColumn(
                        contentPadding = PaddingValues(28.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                    ) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onBack, IconButtonDefaults.shapes()) {
                                    Icon(
                                        painterResource(Design.drawable.back),
                                        stringResource(Res.string.back),
                                    )
                                }
                                Text(
                                    stringResource(families[chosen].name),
                                    Modifier.padding(start = 8.dp),
                                    style = MaterialTheme.typography.displaySmall,
                                )
                            }
                        }
                        families[chosen].samples(this)
                    }
                }
            }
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
                    IconButton(onBack, IconButtonDefaults.shapes()) {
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
        Surface(
            Modifier.fillMaxSize().padding(top = inside.calculateTopPadding()),
            RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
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

/** One component under its official [name], in the code of Material 3. */
internal fun LazyListScope.sample(name: String, content: @Composable () -> Unit) =
    item(name) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            Text(
                name,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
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
