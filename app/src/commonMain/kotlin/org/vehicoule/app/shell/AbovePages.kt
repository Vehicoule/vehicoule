package org.vehicoule.app.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.browse.SearchField
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.back
import org.vehicoule.app.res.forward
import org.vehicoule.app.res.search
import org.vehicoule.design.Controls
import org.vehicoule.design.Joined
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.back
import org.vehicoule.design.res.forward
import org.vehicoule.design.res.search

/**
 * Actions that go together are joined, as on the boards: [index] is the place of this one among
 * [count]. Its name comes under it. [on] when it is a state, like a heart.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Tool(
    index: Int,
    icon: DrawableResource,
    name: StringResource,
    enabled: Boolean = true,
    count: Int = 2,
    on: Boolean? = null,
    onClick: () -> Unit,
) =
    Named(stringResource(name), under = true) {
        FilledTonalIconButton(
            onClick,
            Joined.icon(index, count),
            // As wide as a finger needs: the room added around a narrower one would part them.
            Modifier.minimumInteractiveComponentSize().size(48.dp, 40.dp).semantics {
                if (on != null) toggleableState = ToggleableState(on)
            },
            enabled = enabled,
            colors = aboveColors(on == true),
        ) {
            Icon(painterResource(icon), it)
        }
    }

/**
 * The controls lie on a large image: they are black then, and what is chosen is white. In both
 * themes, because the image is dark in both.
 */
internal val LocalOverImage = compositionLocalOf { false }

/** The ground of a quiet button: on the grey of a phone, or on the white page of a computer. */
@Composable
internal fun quiet() =
    with(MaterialTheme.colorScheme) {
        if (LocalFrame.current.wide) surfaceContainer else surface
    }

/** Of the quiet buttons above a page. */
@Composable
internal fun aboveColors(on: Boolean = false) =
    with(MaterialTheme.colorScheme) {
        if (LocalOverImage.current)
            IconButtonDefaults.filledTonalIconButtonColors(
                if (on) Color.White else Color.Black,
                if (on) Color.Black else Color.White,
                // The ink of the theme would not be seen there.
                disabledContainerColor = Color.Black.copy(alpha = 0.5f),
                disabledContentColor = Color.White.copy(alpha = 0.5f),
            )
        else IconButtonDefaults.filledTonalIconButtonColors(quiet(), onSurface)
    }

/** Above every page of a computer: where it goes, then what is shown, then search. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AbovePages(places: Places) = BoxWithConstraints {
    val frame = LocalFrame.current
    // Beside the player of a small window, the longest sections would leave no room for search.
    val small = maxWidth < 440.dp
    val names = if (small) frame.copy(narrow = true, tight = true) else frame
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (small) 16.dp else Side).height(Above),
        Arrangement.spacedBy(if (small) 4.dp else 12.dp),
        Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Joined.space)) {
            Tool(0, Design.drawable.back, Res.string.back, places.pages.isNotEmpty()) {
                places.close()
            }
            Tool(1, Design.drawable.forward, Res.string.forward, places.canGoForward) {
                places.forward()
            }
        }
        CompositionLocalProvider(LocalFrame provides names) { Universes(places) }
        val page = places.pages.lastOrNull()?.page
        if (page?.startsWith(SEARCH) == true)
            Box(Modifier.weight(1f), Alignment.CenterEnd) {
                SearchField(
                    LocalActions.current.search(page),
                    Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                )
            }
        else SearchButton(places::seek, Modifier.weight(1f))
    }
}

/** At the end of its place. A computer says the shortcut, when there is room for it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SearchButton(onClick: () -> Unit, modifier: Modifier) =
    BoxWithConstraints(modifier, Alignment.CenterEnd) {
        val larger = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // No room for the word: the icon alone, as on a phone.
        if (maxWidth < 140.dp * larger)
            return@BoxWithConstraints Tool(
                0,
                Design.drawable.search,
                Res.string.search,
                count = 1,
                onClick = onClick,
            )
        val whole = 220.dp * larger
        val room = maxWidth >= whole
        FilledTonalButton(
            onClick,
            Controls.button(),
            if (room) Modifier.width(whole) else Modifier,
            colors =
                with(aboveColors()) {
                    ButtonDefaults.filledTonalButtonColors(containerColor, contentColor)
                },
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) {
            Icon(painterResource(Design.drawable.search), null, Modifier.size(20.dp))
            Text(
                stringResource(Res.string.search),
                Modifier.padding(start = 8.dp).then(if (room) Modifier.weight(1f) else Modifier),
                maxLines = 1,
            )
            if (room && LocalFrame.current.bar > 0.dp) Text("⌘ K", Modifier.alpha(0.7f))
        }
    }
