package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.BackupSummary
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.dayName
import org.vehicoule.app.lists.dayOf
import org.vehicoule.app.lists.itemCount
import org.vehicoule.app.lists.listCount
import org.vehicoule.app.lists.timeOf
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.backup
import org.vehicoule.app.res.backup_at
import org.vehicoule.app.res.backup_holds
import org.vehicoule.app.res.backup_last
import org.vehicoule.app.res.backup_make
import org.vehicoule.app.res.backup_never
import org.vehicoule.app.res.cancel
import org.vehicoule.app.res.catalogues
import org.vehicoule.app.res.from_file
import org.vehicoule.app.res.plugins_to_install
import org.vehicoule.app.res.restore
import org.vehicoule.app.res.restore_ask
import org.vehicoule.app.res.restore_why
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.design.Controls
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.globe
import org.vehicoule.design.res.history
import org.vehicoule.design.res.plugin

/** When it was made: "Yesterday, 21:04". */
@Composable
internal fun moment(ms: Long) = stringResource(Res.string.backup_at, dayName(dayOf(ms)), timeOf(ms))

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackupPage() {
    val actions = LocalActions.current
    val backups = actions.backups
    val last by actions.settings.lastBackupMs.collectAsState()
    OpenedPage(actions.places, stringResource(Res.string.backup)) {
        item("last") {
            Column(Modifier.block(), Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(Res.string.backup_last),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    last?.let { moment(it) } ?: stringResource(Res.string.backup_never),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
        }
        item("make") {
            Button(
                backups::make,
                Controls.button(),
                Modifier.block().padding(vertical = 16.dp),
                enabled = !backups.working,
            ) {
                Text(stringResource(Res.string.backup_make))
            }
        }
        item("restore") {
            SettingRow(
                Alone,
                stringResource(Res.string.restore),
                stringResource(Res.string.from_file),
                Design.drawable.history,
                onClick = backups::read,
            )
        }
        item("holds") {
            Text(
                stringResource(Res.string.backup_holds),
                Modifier.block().padding(top = 16.dp),
                MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    backups.found?.let { found ->
        RestoreSheet(found.summary, backups::forget) { backups.restore(found) }
    }
}

@Composable
private fun RestoreSheet(backup: BackupSummary, onClose: () -> Unit, onRestore: () -> Unit) =
    Panel(
        stringResource(Res.string.restore_ask),
        onClose,
        Act(stringResource(Res.string.restore), onRestore),
        listOf(Act(stringResource(Res.string.cancel)) {}),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                stringResource(
                    Res.string.restore_why,
                    moment(backup.madeAtMs),
                    itemCount(backup.items),
                    listCount(backup.lists),
                ),
            )
            val plugins = backup.plugins.map { it.name.ifBlank { it.id } }
            if (plugins.isNotEmpty())
                Fact(Design.drawable.plugin, Res.string.plugins_to_install, plugins)
            if (backup.catalogues.isNotEmpty())
                Fact(Design.drawable.globe, Res.string.catalogues, backup.catalogues)
        }
    }
