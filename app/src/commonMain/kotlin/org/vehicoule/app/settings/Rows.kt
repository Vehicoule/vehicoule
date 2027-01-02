package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.vehicoule.app.shell.BlockWidth
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.blockColors
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.check
import org.vehicoule.design.res.chevron

/** The title of some rows, quieter than that of a part of a page. */
internal fun LazyListScope.group(
    key: String,
    title: @Composable () -> String,
    top: Dp = 12.dp,
    end: @Composable () -> Unit = {},
) =
    item("group $key") {
        Row(
            // An icon at the end is in line with the rest, not the room around it.
            Modifier.padding(start = pageMargin(), end = pageMargin() - 12.dp)
                .padding(top = top)
                .widthIn(max = BlockWidth + 12.dp)
                .heightIn(min = 44.dp)
                .fillMaxWidth(),
            Arrangement.SpaceBetween,
            Alignment.CenterVertically,
        ) {
            Text(
                title(),
                Modifier.weight(1f).semantics { heading() },
                MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleSmall,
            )
            end()
        }
    }

/** Where a row stands among those it is joined to. */
internal class At(val index: Int, val count: Int) {
    val shapes
        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
        @Composable
        get() = ListItemDefaults.segmentedShapes(index, count)
}

/** One alone. */
internal val Alone = At(0, 1)

/** Does something, or opens a page when it [leads] there. Without [onClick] it only says it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingRow(
    at: At,
    name: String,
    detail: String? = null,
    icon: DrawableResource? = null,
    leads: Boolean = false,
    modifier: Modifier = Modifier,
    start: @Composable (() -> Unit)? = icon?.let { { RowIcon(it) } },
    end: @Composable (() -> Unit)? = if (leads) ({ Quiet(Design.drawable.chevron) }) else null,
    onClick: (() -> Unit)?,
) =
    if (onClick == null)
        ListItem(
            modifier = modifier.block(),
            shapes = at.shapes,
            leadingContent = start,
            trailingContent = end,
            supportingContent = detail?.let { { Text(it) } },
            colors = blockColors(),
        ) {
            Name(name)
        }
    else
        SegmentedListItem(
            onClick,
            at.shapes,
            modifier.block(),
            leadingContent = start,
            trailingContent = end,
            supportingContent = detail?.let { { Text(it) } },
            colors = blockColors(),
        ) {
            Name(name)
        }

/** One of several, of which a single one is [chosen]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChoiceRow(at: At, name: String, chosen: Boolean, onClick: () -> Unit) =
    SegmentedListItem(
        chosen,
        onClick,
        at.shapes,
        Modifier.block(),
        trailingContent = if (chosen) ({ RowIcon(Design.drawable.check) }) else null,
        colors = blockColors(),
    ) {
        Name(name)
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SwitchRow(
    at: At,
    name: String,
    detail: String?,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) =
    SegmentedListItem(
        on,
        onChange,
        at.shapes,
        // Said as the switch it holds: the row alone would be a checkbox.
        Modifier.block().semantics { role = Role.Switch },
        trailingContent = { Switch(on, null) },
        supportingContent = detail?.let { { Text(it) } },
        colors = blockColors(),
    ) {
        Name(name)
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Name(name: String) = Text(name, style = MaterialTheme.typography.bodyLargeEmphasized)

@Composable
internal fun RowIcon(icon: DrawableResource) =
    Icon(painterResource(icon), null, Modifier.size(24.dp))

@Composable
private fun Quiet(icon: DrawableResource) =
    Icon(
        painterResource(icon),
        null,
        Modifier.size(24.dp),
        MaterialTheme.colorScheme.onSurfaceVariant,
    )
