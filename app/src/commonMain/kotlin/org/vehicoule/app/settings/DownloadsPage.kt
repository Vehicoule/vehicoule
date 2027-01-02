package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.lists.Ask
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.lists.size
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.device_remove_all
import org.vehicoule.app.res.device_remove_all_ask
import org.vehicoule.app.res.device_remove_all_why
import org.vehicoule.app.res.download_group
import org.vehicoule.app.res.downloads
import org.vehicoule.app.res.library_stays
import org.vehicoule.app.res.remove
import org.vehicoule.app.res.room
import org.vehicoule.app.res.room_limit
import org.vehicoule.app.res.room_no_limit
import org.vehicoule.app.res.wifi_only
import org.vehicoule.app.res.wifi_only_why
import org.vehicoule.app.shell.LocalFrame
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.blockColors

@Composable
internal fun DownloadsPage() {
    val actions = LocalActions.current
    val values by actions.settings.values.collectAsState()
    val some by
        remember(actions) {
                actions.downloads.states.map { it.isNotEmpty() }.distinctUntilChanged()
            }
            .collectAsState(actions.downloads.states.value.isNotEmpty())
    var asking by remember { mutableStateOf(false) }
    // A computer does not know mobile data.
    val phone = LocalFrame.current.bar == 0.dp
    OpenedPage(actions.places, stringResource(Res.string.downloads)) {
        if (phone) {
            group("download", { stringResource(Res.string.download_group) }, top = 0.dp)
            item("wifi") {
                SwitchRow(
                    Alone,
                    stringResource(Res.string.wifi_only),
                    stringResource(Res.string.wifi_only_why),
                    !values.downloadOnMobileData,
                ) {
                    actions.set { copy(downloadOnMobileData = !it) }
                }
            }
        }
        group("room", { stringResource(Res.string.room) }, top = if (phone) 12.dp else 0.dp)
        item("limit") {
            Limit(if (some) At(0, 2) else Alone, values.downloadLimitBytes) {
                actions.set { copy(downloadLimitBytes = it) }
            }
        }
        if (some)
            item("remove") {
                SettingRow(
                    At(1, 2),
                    stringResource(Res.string.device_remove_all),
                    stringResource(Res.string.library_stays),
                ) {
                    asking = true
                }
            }
    }
    if (asking)
        Ask(
            stringResource(Res.string.device_remove_all_ask),
            stringResource(Res.string.device_remove_all_why),
            stringResource(Res.string.remove),
            { asking = false },
        ) {
            actions.removeDownloads(actions.downloads.states.value.keys)
        }
}

private const val GIGABYTE = 1_000_000_000L

/** In gigabytes. After the last one, no limit. */
private val LIMITS = listOf(1, 2, 5, 10, 20, 50, 100, 200)

/** The place of a limit on the slider: the nearest one above, which erases nothing. */
internal fun placeOf(limit: Long?): Int =
    if (limit == null) LIMITS.size
    else LIMITS.indexOfFirst { it * GIGABYTE >= limit }.takeIf { it >= 0 } ?: LIMITS.size

internal fun limitAt(place: Int): Long? = LIMITS.getOrNull(place)?.let { it * GIGABYTE }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Limit(at: At, limit: Long?, onLimit: (Long?) -> Unit) {
    val place =
        remember(limit) {
            SliderState(placeOf(limit).toFloat(), LIMITS.size - 1, 0f..LIMITS.size.toFloat())
        }
    val chosen = limitAt(place.value.roundToInt())
    val words =
        if (chosen == null) stringResource(Res.string.room_no_limit)
        else stringResource(Res.string.room_limit, size(chosen))
    val name = stringResource(Res.string.room)
    ListItem(
        modifier = Modifier.block(),
        shapes = at.shapes,
        supportingContent = {
            Slider(
                place,
                onValueChange = { place.value = it },
                Modifier.fillMaxWidth().semantics {
                    contentDescription = name
                    stateDescription = words
                },
                onValueChangeFinished = { onLimit(limitAt(place.value.roundToInt())) },
                colors =
                    SliderDefaults.colors(
                        inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
            )
        },
        colors = blockColors(),
    ) {
        Column { Text(words, style = MaterialTheme.typography.bodyLargeEmphasized) }
    }
}
