package org.vehicoule.design

import androidx.collection.intListOf
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Under what opens the menu, or over it when there is no room, and never touching it. The offset of
 * the official places only goes one way: over the button, it would push the menu onto it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun menuPlace() =
    with(LocalDensity.current) { 4.dp.roundToPx() }
        .let { gap ->
            MenuDefaults.rememberDropdownMenuPopupPositionProvider(
                remember(gap) {
                    MenuAnchorPosition.Custom(
                        { intListOf(anchorBounds.left, anchorBounds.right - menuSize.width) },
                        {
                            intListOf(
                                anchorBounds.bottom + gap,
                                anchorBounds.top - gap - menuSize.height,
                            )
                        },
                    )
                },
            )
        }
