package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.lists.Sheet
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.design.Controls
import org.vehicoule.design.Quiet

/** What a button of a [Panel] does. */
internal class Act(val name: String, val onClick: () -> Unit)

/**
 * Something to read, and what can be done about it: a sheet on a phone, a dialog on a computer.
 * [main] is the filled button. Each of them closes it first: what is shown may go away with it.
 * [clear]: always a sheet, and what is above it is not darkened.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Panel(
    title: String,
    onClose: () -> Unit,
    main: Act?,
    others: List<Act>,
    clear: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (LocalFrame.current.wide && !clear) {
        fun button(act: Act) = {
            onClose()
            act.onClick()
        }
        return AlertDialog(
            onClose,
            {
                if (main != null)
                    Button(button(main), Controls.button()) {
                        Text(main.name)
                    }
            },
            dismissButton = {
                for (act in others) TextButton(button(act), Controls.button()) { Text(act.name) }
            },
            title = { Text(title) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        )
    }
    Sheet(onClose, title, clear) { close ->
        fun button(act: Act) = { close(act.onClick) }
        Column(
            Modifier.padding(horizontal = 16.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            content()
            if (main != null)
                Button(
                    button(main),
                    Controls.button(),
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Text(main.name)
                }
            for (act in others) FilledTonalButton(
                button(act),
                Controls.button(),
                Modifier.fillMaxWidth(),
                colors = Quiet.button,
            ) {
                Text(act.name)
            }
        }
    }
}

/** An icon, its [title] and the [lines] under it. */
@Composable
internal fun Fact(icon: DrawableResource, title: StringResource, lines: List<String>) {
    val name = stringResource(title)
    Row(
        // Read as one sentence.
        Modifier.clearAndSetSemantics { contentDescription = "$name ${lines.joinToString()}" },
        Arrangement.spacedBy(16.dp),
    ) {
        RowIcon(icon)
        Column {
            Text(name, style = MaterialTheme.typography.titleSmall)
            for (line in lines) Text(
                line,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
