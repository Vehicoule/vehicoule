package org.vehicoule.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import kotlin.time.measureTimedValue
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Engine
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Player
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe
import org.vehicoule.app.catalog.Catalog
import org.vehicoule.app.catalog.StillPage
import org.vehicoule.design.VehicouleTheme

/** What the test page asks the system. Null when the user changed their mind. */
class Pickers(
    val folder: suspend () -> Pair<String, String>?,
    val file: suspend () -> ByteArray?,
    val shareLink: suspend (String) -> Unit = {},
    val shareFile: suspend (name: String, bytes: ByteArray) -> Unit = { _, _ -> },
    val saveFile: suspend (name: String, bytes: ByteArray) -> Boolean = { _, _ -> false },
    val incoming: IncomingInbox = IncomingInbox(),
    val backupFile: suspend () -> ByteArray? = file,
)

/**
 * Not a screen of the app: bare buttons to try the engine by hand while it is built. Each block
 * adds its own; step 3 replaces it. [bar] is the height of the window's own buttons on the Mac.
 */
@Composable
fun TestPage(
    engine: Engine,
    pick: Pickers,
    checks: Map<String, suspend () -> String>,
    onDownload: () -> Unit = {},
    speed: Map<String, suspend () -> String> = emptyMap(),
    bar: Dp = 0.dp,
) = VehicouleTheme {
    val pages = remember { mutableStateListOf("tests") }
    val back = { if (pages.size > 1) pages.removeAt(pages.lastIndex) }
    NavDisplay(pages, onBack = { back() }) { page ->
        NavEntry(page) {
            when {
                page == "still" -> StillPage()
                page.startsWith("catalog") ->
                    Catalog(
                        page.removePrefix("catalog").toIntOrNull(),
                        onOpen = { pages += "catalog$it" },
                        onBack = { back() },
                        bar,
                    )
                else ->
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.padding(top = bar)) {
                            Tests(engine, pick, checks, onDownload, speed) { pages += it }
                        }
                    }
            }
        }
    }
}

@Composable
private fun Tests(
    engine: Engine,
    pick: Pickers,
    checks: Map<String, suspend () -> String>,
    onDownload: () -> Unit,
    speed: Map<String, suspend () -> String>,
    onPage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val shelf = remember(engine) { engine.library.shelf(Shelf.SAVED, Universe.MUSIC, trackOnly) }
    val saved by shelf.collectAsState(emptyList())
    val marks by engine.library.marks.collectAsState()
    val folders by engine.library.folders.collectAsState()
    val plugins by engine.plugins.installed.collectAsState()
    val results = remember { mutableStateMapOf<String, String>() }
    val measured = remember { mutableStateMapOf<String, String>() }
    var said by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var here by remember { mutableStateOf(emptyList<Item>()) }
    var hereTime by remember { mutableStateOf("") }
    var online by remember { mutableStateOf(Found()) }
    val sharing = rememberSharingView(engine, pick)

    val trial = remember(engine) { OnlineTrial(engine, scope) }

    LaunchedEffect(text) {
        val (found, time) = measureTimedValue { engine.library.search(text, Universe.MUSIC, 20) }
        here = found
        hereTime = if (text.isBlank()) "" else " ($time)"
    }

    val downloads = downloadsSection(engine, online.list.items, saved, onDownload)
    Surface(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.safeDrawingPadding()) {
            trial.refused?.let { item { Line("Nothing was written", "$it") } }
            item { Title("Samples") }
            item {
                Buttons {
                    Button({ onPage("catalog") }) { Text("Components") }
                    TextButton({ onPage("still") }) { Text("Almost empty page") }
                }
            }

            item { Title("Player") }
            item { Playing(engine.player) }

            item { Title("Folders") }
            item {
                Buttons {
                    Button({
                        trial.edit {
                            pick.folder()?.let { (at, name) -> engine.library.addFolder(at, name) }
                        }
                    }) {
                        Text("Add a folder")
                    }
                    TextButton({ trial.edit { engine.library.scan() } }) { Text("Scan again") }
                }
            }
            items(folders, key = { "folder ${it.location}" }) { folder ->
                Line(folder.name, "${folder.state}, ${folder.files} files") {
                    TextButton({
                        trial.edit { engine.library.removeFolder(folder.location) }
                    }) {
                        Text("Remove")
                    }
                }
            }

            item { Title("Plugins") }
            item {
                Buttons {
                    Button({
                        scope.launch { pick.file()?.let { said = install(engine, it) } }
                    }) {
                        Text("Install from a file")
                    }
                    Text(said)
                }
            }
            items(plugins, key = { "plugin ${it.info.id}" }) { plugin ->
                val state =
                    if (!plugin.enabled) "off" else if (plugin.failing) "failing" else "fine"
                Line("${plugin.info.name} ${plugin.info.version}", state) {
                    val id = plugin.info.id
                    Row {
                        TextButton({
                            trial.edit { engine.plugins.enable(id, !plugin.enabled) }
                        }) {
                            Text(if (plugin.enabled) "Turn off" else "Turn on")
                        }
                        TextButton({ trial.edit { engine.plugins.remove(id) } }) {
                            Text("Remove")
                        }
                    }
                }
            }

            item { Title("Search") }
            item {
                TextField(
                    text,
                    { text = it },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("Title, artist or album") },
                    singleLine = true,
                )
            }
            item {
                Buttons {
                    Button({
                        scope.launch {
                            engine.online.search(text, Universe.MUSIC, trackOnly).collect {
                                online = it
                            }
                        }
                    }) {
                        Text("Search with the plugins")
                    }
                    if (online.loading) Text("Searching…")
                    online.problems.forEach { Text("${it.plugin}: ${it.problem}") }
                }
            }
            tracks("online", online.list.items, marks.liked, trial)
            if (text.isNotBlank()) {
                item { Title("In the library$hereTime") }
                tracks("found", here, marks.liked, trial)
            }

            sharingAndBackup(sharing, saved, scope)
            onlineSection(trial, marks.liked)

            downloads()

            item { Title("This device") }
            items(checks.keys.toList()) { name ->
                Line(name, results[name] ?: "Not run")
            }
            item {
                Buttons {
                    TextButton({
                        scope.launch {
                            runChecks(checks) { name, result -> results[name] = result }
                        }
                    }) {
                        Text("Run the checks")
                    }
                    TextButton({
                        scope.launch {
                            val all = speed + ("Player" to { playerSpeed(engine) })
                            for (name in all.keys) measured[name] = "Measuring"
                            runChecks(all) { name, result -> measured[name] = result }
                        }
                    }) {
                        Text("Measure the speed")
                    }
                }
            }
            items(measured.keys.toList()) { Line(it, measured[it].orEmpty()) }

            // Last: nobody scrolls past 20,000 songs.
            item { Title("Saved: ${saved.size}") }
            tracks("saved", saved, marks.liked, trial)
        }
    }
}

internal val trackOnly = setOf(Kind.TRACK)

private suspend fun install(engine: Engine, file: ByteArray): String =
    when (val read = engine.plugins.read(file)) {
        is Answer.Failed -> "${read.problem}"
        is Answer.Ok ->
            when (val done = engine.plugins.install(read.value)) {
                is Answer.Failed -> "${done.problem}"
                is Answer.Ok -> "Installed. It may contact ${read.value.info.hosts.joinToString()}"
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

internal fun LazyListScope.tracks(
    where: String,
    items: List<Item>,
    liked: Set<ItemId>,
    trial: OnlineTrial,
) =
    items(items.size, key = { "$where ${items[it].id.value}" }) { index ->
        val item = items[index]
        val isLiked = item.id in liked
        Line(item.title, item.creators.joinToString { it.name }) {
            Row {
                TextButton({ trial.edit { trial.engine.library.like(item, !isLiked) } }) {
                    Text(if (isLiked) "Liked" else "Like")
                }
                TextButton({ trial.engine.player.play(items, index) }) { Text("Play") }
            }
        }
    }

@Composable
private fun Playing(player: Player) {
    val state by player.state.collectAsState()
    val queue by player.queue.collectAsState()
    var position by remember { mutableLongStateOf(0) }
    LaunchedEffect(state.clock) {
        do withFrameMillis { position = state.clock.now() } while (state.clock.speed != 0f)
    }
    Line(
        state.current?.item?.title ?: "Nothing",
        listOfNotNull(
                state.status.name,
                "${position / 1000} / ${(state.durationMs ?: 0) / 1000} s",
                "${queue.current + 1} of ${queue.entries.size}",
                state.problem?.name,
            )
            .joinToString(", "),
    )
    val playing = state.status == Status.PLAYING || state.status == Status.LOADING
    Buttons {
        TextButton(player::previous) { Text("Previous") }
        Button(
            { if (playing) player.pause() else player.resume() },
            enabled = state.current != null,
        ) {
            Text(if (playing) "Pause" else "Play")
        }
        TextButton(player::next) { Text("Next") }
        TextButton({ player.seek(position + 30_000) }) { Text("+30 s") }
        TextButton({ player.shuffle(!state.shuffled) }) {
            Text(if (state.shuffled) "Shuffled" else "Shuffle")
        }
        TextButton(player::stop) { Text("Stop") }
    }
}

@Composable
internal fun Line(title: String, detail: String, actions: @Composable (() -> Unit)? = null) =
    ListItem(supportingContent = { Text(detail) }, trailingContent = actions) { Text(title) }

@Composable
internal fun Buttons(content: @Composable () -> Unit) =
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        content()
    }

@Composable
internal fun Title(text: String) =
    Text(
        text,
        Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleLarge,
    )
