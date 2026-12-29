package org.vehicoule.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.vehicoule.api.Engine
import org.vehicoule.api.Player
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.design.VehicouleTheme

/**
 * Not a screen of the app: bare buttons to try the engine by hand while it is built. Each block
 * adds its own; step 3 replaces it.
 */
@Composable
fun TestPage(engine: Engine, checks: Map<String, suspend () -> String>) = VehicouleTheme {
    val scope = rememberCoroutineScope()
    val shelf = remember(engine) { engine.library.shelf(Shelf.SAVED, Universe.MUSIC) }
    val items by shelf.collectAsState(emptyList())
    val marks by engine.library.marks.collectAsState()
    val results = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(checks) { runChecks(checks) { name, result -> results[name] = result } }

    Surface(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.safeDrawingPadding()) {
            item { Title("This device") }
            items(checks.keys.toList()) { name ->
                ListItem(supportingContent = { Text(results[name] ?: "…") }) { Text(name) }
            }
            item { Title("Player (demo, no sound yet)") }
            item { Playing(engine.player) }
            item { Title("Library (demo)") }
            items(items, key = { it.id.value }) { item ->
                val liked = item.id in marks.liked
                ListItem(
                    supportingContent = { Text(item.creators.joinToString { it.name }) },
                    trailingContent = {
                        Row {
                            TextButton({ scope.launch { engine.library.like(item, !liked) } }) {
                                Text(if (liked) "Liked" else "Like")
                            }
                            TextButton({ engine.player.play(items, items.indexOf(item)) }) {
                                Text("Play")
                            }
                        }
                    },
                ) {
                    Text(item.title)
                }
            }
        }
    }
}

/** Runs them one by one and says whether all of them passed. */
suspend fun runChecks(
    checks: Map<String, suspend () -> String>,
    report: (name: String, result: String) -> Unit,
): Boolean {
    var passed = true
    for ((name, check) in checks) {
        val result = runCatching { check() }
        if (result.isFailure) passed = false
        report(name, result.fold({ "OK: $it" }, { "FAILED: $it" }))
    }
    return passed
}

@Composable
private fun Playing(player: Player) {
    val state by player.state.collectAsState()
    var position by remember { mutableLongStateOf(0) }
    LaunchedEffect(state.clock) {
        do withFrameMillis { position = state.clock.now() } while (state.clock.speed != 0f)
    }
    ListItem(
        supportingContent = {
            Text("${state.status}  ${position / 1000} / ${(state.durationMs ?: 0) / 1000} s")
        },
    ) {
        Text(state.current?.item?.title ?: "Nothing")
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        TextButton(player::previous) { Text("Previous") }
        Button(
            { if (state.status == Status.PLAYING) player.pause() else player.resume() },
            enabled = state.current != null,
        ) {
            Text(if (state.status == Status.PLAYING) "Pause" else "Play")
        }
        TextButton(player::next) { Text("Next") }
        TextButton(player::stop) { Text("Stop") }
    }
}

@Composable
private fun Title(text: String) =
    Text(
        text,
        Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleLarge,
    )
