package org.vehicoule.app.lists

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.shell.Named
import org.vehicoule.design.Joined
import org.vehicoule.design.Quiet

/** One thing to do with a whole album or playlist. [on] when it is a state, like a heart. */
internal class Action(
    val icon: DrawableResource,
    val name: String,
    val on: Boolean? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * What can be done with a whole page: official joined buttons. The one under the finger grows, its
 * neighbours give way. What does not fit goes in a menu, behind an official button.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ActionGroup(actions: List<Action>) =
    ButtonGroup(
        { ButtonGroupDefaults.OverflowIndicator(it) },
        Modifier.widthIn(max = 64.dp * actions.size),
        horizontalArrangement = Arrangement.spacedBy(Joined.space),
    ) {
        actions.forEachIndexed { i, action ->
            customItem(
                {
                    val touch = remember { MutableInteractionSource() }
                    Named(
                        action.name,
                        under = true,
                        modifier = Modifier.weight(1f).animateWidth(touch),
                    ) {
                        FilledTonalIconButton(
                            action.onClick,
                            Joined.icon(i, actions.size),
                            Modifier.fillMaxWidth().height(48.dp).semantics {
                                if (action.on != null) toggleableState = ToggleableState(action.on)
                            },
                            enabled = action.enabled,
                            colors = Quiet.icon,
                            interactionSource = touch,
                        ) {
                            Icon(painterResource(action.icon), it)
                        }
                    }
                },
                { menu ->
                    DropdownMenuItem(
                        onClick = {
                            action.onClick()
                            menu.dismiss()
                        },
                        text = { Text(action.name) },
                        enabled = action.enabled,
                        leadingIcon = {
                            Icon(
                                painterResource(action.icon),
                                null,
                                Modifier.size(MenuDefaults.LeadingIconSize),
                            )
                        },
                    )
                },
            )
        }
    }

/**
 * The official way to join buttons of which one is on. With icons, only that one shows its word.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Connected(
    names: List<StringResource>,
    chosen: Int,
    onChoose: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icons: List<DrawableResource> = emptyList(),
) {
    // Equal parts of the width, unless large text would not fit: the group then scrolls.
    val equal = icons.isEmpty() && LocalDensity.current.fontScale <= 1.15f
    val scroll = if (equal) Modifier else Modifier.horizontalScroll(rememberScrollState())
    Row(
        modifier.then(scroll).selectableGroup(),
        Arrangement.spacedBy(Joined.space),
    ) {
        names.forEachIndexed { i, name ->
            val text = stringResource(name)
            ToggleButton(
                i == chosen,
                { onChoose(i) },
                (if (equal) Modifier.weight(1f) else Modifier).semantics {
                    // Only one is on at a time.
                    role = Role.RadioButton
                },
                shapes = Joined.toggle(i, names.size),
                contentPadding = PaddingValues(horizontal = if (equal) 4.dp else 14.dp),
            ) {
                icons.getOrNull(i)?.let {
                    Icon(
                        painterResource(it),
                        if (i == chosen) null else text,
                        Modifier.size(ToggleButtonDefaults.IconSize),
                    )
                }
                if (icons.isEmpty() || i == chosen)
                    Text(
                        text,
                        Modifier.padding(
                            start = if (icons.isEmpty()) 0.dp else ToggleButtonDefaults.IconSpacing,
                        ),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                    )
            }
        }
    }
}
