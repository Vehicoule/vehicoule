package org.vehicoule.app.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Cover
import org.vehicoule.api.Kind
import org.vehicoule.app.pictures.BlurredCover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.play
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.margin
import org.vehicoule.app.shell.pageMargin
import org.vehicoule.design.PlayButton
import org.vehicoule.design.PlaySize
import org.vehicoule.design.rememberCoverCut
import org.vehicoule.design.rememberPlayCorner
import org.vehicoule.design.trim

/**
 * What the top of a page says: [over] its title, why it is there. [onBy] opens the page of who made
 * it, [onOpen] that of what the image shows.
 */
internal class Headline(
    val title: String,
    val covers: List<Cover>,
    val by: String?,
    val about: String?,
    val kind: Kind,
    val onBy: (() -> Unit)? = null,
    val over: String? = null,
    val onOpen: (() -> Unit)? = null,
    /** Its picture may still come. */
    val loading: Boolean = false,
)

/** Half of the play button hangs under the image. */
private val Half = PlaySize.LARGE.container / 2

/**
 * The large image, up to the top of the screen, with the words on it and the play button on its
 * edge. On a phone the cover is the image. On a computer, and for a person, it stands on itself
 * blurred. [onEdge] says where the image ends: large text makes it taller.
 */
@Composable
internal fun Head(
    headline: Headline,
    playing: Boolean,
    onPlay: (Boolean) -> Unit,
    height: Dp,
    top: Dp,
    onEdge: (Int) -> Unit,
    actions: @Composable (() -> Unit)?,
    /** Whether the words have room between the cover and the button. */
    large: Boolean,
    playable: Boolean,
) {
    val wide = LocalFrame.current.wide
    val aside = wide || headline.kind == Kind.PERSON
    val side = pageMargin()
    val corner = rememberPlayCorner(playing, PlaySize.LARGE)
    val touch = remember { MutableInteractionSource() }
    Column {
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = height)
                .onSizeChanged { onEdge(it.height) }
                .then(
                    headline.onOpen?.let {
                        // What shows the touch is on the image, which is cut.
                        Modifier.clickable(touch, null, role = Role.Button, onClick = it)
                    } ?: Modifier,
                ),
            Alignment.BottomStart,
        ) {
            val image =
                Modifier.matchParentSize()
                    .trim(rememberCoverCut(corner, side), MaterialTheme.colorScheme.surface)
                    .indication(touch, ripple(color = Color.White))
                    .shade(if (aside) 0.1f else 0.35f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            if (aside) BlurredCover(headline.covers.firstOrNull(), image)
            else Covers(headline.covers, null, image)
            val inside = Modifier.padding(start = side, top = top + 8.dp, end = side, bottom = side)
            val small =
                @Composable {
                    Covers(
                        headline.covers,
                        if (headline.kind == Kind.PERSON) shapeOf(headline.kind)
                        else MaterialTheme.shapes.extraLarge,
                        Modifier.size(if (large) 208.dp else 144.dp),
                        iconOf(headline.kind).takeIf { !headline.loading },
                    )
                }
            // Large text needs the whole width of a phone.
            if (aside && !large && LocalDensity.current.fontScale > 1.3f)
                Column(inside, Arrangement.spacedBy(16.dp)) {
                    small()
                    Words(headline, Modifier.padding(bottom = Half))
                }
            else if (aside)
                Row(
                    inside,
                    Arrangement.spacedBy(if (large) 24.dp else 16.dp),
                    Alignment.Bottom,
                ) {
                    small()
                    // Beside the button, or above it in a narrow page.
                    Words(
                        headline,
                        if (large) Modifier.weight(1f).padding(end = 104.dp)
                        else Modifier.weight(1f).padding(bottom = Half),
                    )
                }
            else
                Words(
                    headline,
                    Modifier.padding(start = side, top = top + 8.dp, end = side, bottom = 24.dp),
                    // The title is above the button: it has the whole width.
                    beside = 96.dp,
                )
            PlayButton(
                playing,
                onPlay,
                stringResource(Res.string.play),
                corner,
                Modifier.align(Alignment.BottomEnd).padding(end = side).offset(y = Half),
                playable,
            )
        }
        if (actions == null) Spacer(Modifier.height(Half))
        else
            Box(
                Modifier.margin().padding(top = 12.dp, end = 88.dp, bottom = 12.dp).heightIn(48.dp),
            ) {
                actions()
            }
    }
}

@Composable
private fun Words(headline: Headline, modifier: Modifier, beside: Dp = 0.dp) =
    Column(modifier, Arrangement.spacedBy(4.dp)) {
        if (headline.over != null)
            Text(
                headline.over,
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelLarge,
            )
        Text(
            headline.title,
            // With nothing under it, it is the one beside the button.
            Modifier.padding(
                    end = if (headline.by == null && headline.about == null) beside else 0.dp,
                )
                .semantics { heading() },
            Color.White,
            overflow = TextOverflow.Ellipsis,
            maxLines = 3,
            style = MaterialTheme.typography.displaySmall,
        )
        val onBy = headline.onBy
        // Both lines are touched as one: together they are as high as a finger needs.
        Column(
            if (onBy == null) Modifier.padding(end = beside)
            else
                Modifier.padding(end = beside)
                    .clickable(role = Role.Button, onClick = onBy)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            if (headline.by != null)
                Text(
                    headline.by,
                    color = Color.White,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    style = MaterialTheme.typography.titleMedium,
                )
            if (headline.about != null)
                Text(
                    headline.about,
                    color = Color.White.copy(alpha = 0.85f),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1,
                    style = MaterialTheme.typography.bodyMedium,
                )
        }
    }

/** White words are read on any picture: it darkens from [from] down, and a little at its top. */
internal fun Modifier.shade(from: Float): Modifier {
    val shade =
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.35f),
            from to Color.Black.copy(alpha = 0.15f),
            0.75f to Color.Black.copy(alpha = 0.65f),
            1f to Color.Black.copy(alpha = 0.75f),
        )
    return drawWithContent {
        drawContent()
        drawRect(shade)
    }
}
