package org.vehicoule.app.lists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.catalogue_address
import org.vehicoule.app.res.playlist_name
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.design.Controls
import org.vehicoule.design.menuPlace
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.check

/**
 * One line of a menu. [chosen] when it is one of several, null when it does something. [leads]:
 * something else takes the place of the menu, which then does not close.
 */
internal class Choice(
    val name: String,
    val icon: DrawableResource? = null,
    val chosen: Boolean? = null,
    val leads: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * A sheet on the phone, a menu on a computer, on the edge of what opened it. [clear]: what is above
 * the sheet is not darkened.
 */
@Composable
internal fun Choices(
    groups: List<List<Choice>>,
    onClose: () -> Unit,
    title: String? = null,
    clear: Boolean = false,
) =
    if (LocalFrame.current.wide) ChoicesMenu(groups, onClose)
    else
        Sheet(onClose, title, clear) { close ->
            for ((i, group) in groups.withIndex()) {
                Column(
                    Modifier.padding(top = if (i == 0) 0.dp else 12.dp),
                    Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    for (choice in group) ChoiceRow(choice) { close {} }
                }
            }
        }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(
    onClose: () -> Unit,
    title: String?,
    clear: Boolean = false,
    content: @Composable (close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden)
    val scope = rememberCoroutineScope()
    // Nothing follows when the finger caught the sheet on its way down.
    val close: (() -> Unit) -> Unit = { then ->
        scope
            .launch { sheet.hide() }
            .invokeOnCompletion {
                if (!sheet.isVisible) {
                    onClose()
                    then()
                }
            }
    }
    val scrim = if (clear) Color.Transparent else BottomSheetDefaults.ScrimColor
    ModalBottomSheet(onClose, sheetState = sheet, scrimColor = scrim) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 8.dp, bottom = 16.dp),
        ) {
            if (title != null)
                Text(
                    title,
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics {
                        heading()
                    },
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                    style = MaterialTheme.typography.titleLarge,
                )
            content(close)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChoiceRow(choice: Choice, close: () -> Unit) {
    val onClick = {
        choice.onClick()
        if (!choice.leads) close()
    }
    val icon: @Composable (() -> Unit)? =
        choice.icon?.let { { Icon(painterResource(it), null, Modifier.size(24.dp)) } }
    val text = @Composable { Text(choice.name) }
    // The sheet is already behind it.
    val colors = ListItemDefaults.segmentedColors(containerColor = Color.Transparent)
    if (choice.chosen == null)
        SegmentedListItem(
            onClick,
            ListItemDefaults.shapes(),
            leadingContent = icon,
            colors = colors,
        ) {
            text()
        }
    else
        SegmentedListItem(
            choice.chosen,
            onClick,
            ListItemDefaults.shapes(),
            leadingContent = icon,
            trailingContent =
                if (choice.chosen) ({ Icon(painterResource(Design.drawable.check), null) })
                else null,
            colors = colors,
        ) {
            text()
        }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChoicesMenu(groups: List<List<Choice>>, onClose: () -> Unit) =
    DropdownMenuPopup(true, onClose, popupPositionProvider = menuPlace()) {
        groups.forEachIndexed { g, group ->
            DropdownMenuGroup(
                MenuDefaults.groupShape(g, groups.size),
                Modifier.padding(top = if (g == 0) 0.dp else MenuDefaults.GroupSpacing),
            ) {
                group.forEachIndexed { i, choice ->
                    val onClick = {
                        choice.onClick()
                        if (!choice.leads) onClose()
                    }
                    val shapes = Controls.menuItem(i, group.size)
                    val icon: @Composable (() -> Unit)? = choice.icon?.let { { MenuIcon(it) } }
                    if (choice.chosen == null)
                        DropdownMenuItem(
                            onClick,
                            { Text(choice.name) },
                            shapes.shape,
                            leadingIcon = icon,
                        )
                    else
                        SelectableDropdownMenuItem(
                            choice.chosen,
                            onClick,
                            { Text(choice.name) },
                            shapes,
                            leadingIcon = icon,
                            selectedLeadingIcon = { MenuIcon(Design.drawable.check) },
                        )
                }
            }
        }
    }

@Composable
private fun MenuIcon(icon: DrawableResource) =
    Icon(painterResource(icon), null, Modifier.size(MenuDefaults.LeadingIconSize))

/** What a field is for, and the keyboard that suits it. */
internal enum class Asked(val what: StringResource, val keyboard: KeyboardOptions) {
    PLAYLIST_NAME(
        Res.string.playlist_name,
        KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    ),
    ADDRESS(
        Res.string.catalogue_address,
        KeyboardOptions(
            KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            KeyboardType.Uri,
            ImeAction.Done,
        ),
    ),
}

/** Asks for some words, where the menu was. [verb] is what the button does. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun NameChoice(
    title: String,
    verb: String,
    before: String,
    onClose: () -> Unit,
    asked: Asked = Asked.PLAYLIST_NAME,
    onDone: (String) -> Unit,
) =
    if (LocalFrame.current.wide)
        DropdownMenuPopup(true, onClose, popupPositionProvider = menuPlace()) {
            DropdownMenuGroup(MenuDefaults.groupShapes()) {
                Name(asked, verb, before, Modifier.padding(8.dp).widthIn(max = 320.dp)) {
                    onDone(it)
                    onClose()
                }
            }
        }
    else
        Sheet(onClose, title) { close ->
            Name(asked, verb, before, Modifier.padding(horizontal = 16.dp)) {
                onDone(it)
                close {}
            }
        }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Name(
    asked: Asked,
    verb: String,
    before: String,
    modifier: Modifier,
    onDone: (String) -> Unit,
) {
    var name by
        rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(before, TextRange(0, before.length)))
        }
    val done = { if (name.text.isNotBlank()) onDone(name.text.trim()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val field: @Composable (Modifier) -> Unit = { modifier ->
        WordsField(asked, name, { name = it }, modifier.focusRequester(focus), done)
    }
    val button =
        @Composable {
            Button(
                done,
                Controls.button(),
                enabled = name.text.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 20.dp),
            ) {
                Text(verb)
            }
        }
    // Large text leaves no room for both on one line.
    if (LocalDensity.current.fontScale > 1.3f)
        Column(modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.End) {
            field(Modifier.fillMaxWidth())
            button()
        }
    else
        Row(
            modifier.fillMaxWidth(),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            field(Modifier.weight(1f))
            button()
        }
}

@Composable
internal fun WordsField(
    asked: Asked,
    name: TextFieldValue,
    onName: (TextFieldValue) -> Unit,
    modifier: Modifier,
    onDone: () -> Unit,
) {
    val what = stringResource(asked.what)
    TextField(
        name,
        onName,
        // The official field only says what it is while it is empty.
        modifier.semantics { contentDescription = what },
        placeholder = { Text(what) },
        keyboardOptions = asked.keyboard,
        keyboardActions = KeyboardActions { onDone() },
        singleLine = true,
        shape = Controls.shape,
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
    )
}
