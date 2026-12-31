package org.vehicoule.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.vehicoule.api.Answer
import org.vehicoule.api.Engine
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.Problem
import org.vehicoule.api.Universe

/** What the online part of the test page shows. Kept while the page scrolls. */
internal class OnlineTrial(val engine: Engine, val scope: CoroutineScope) {
    var home by mutableStateOf(Page())
        private set

    var lyrics by mutableStateOf("")
        private set

    /** Why the last edit was not written. */
    var refused by mutableStateOf<Problem?>(null)
        private set

    private var loading: Job? = null

    fun edit(ask: suspend () -> Answer<Unit>?) {
        scope.launch { refused = (ask() as? Answer.Failed)?.problem }
    }

    fun loadHome() {
        loading?.cancel()
        loading = scope.launch {
            engine.online.page(Place.Home(Universe.MUSIC)).collect { home = it }
        }
    }

    fun loadLyrics(item: Item) {
        lyrics = "Looking for the lyrics…"
        scope.launch {
            lyrics =
                when (val answer = engine.online.lyrics(item)) {
                    is Answer.Failed -> "${item.title}: ${answer.problem}"
                    is Answer.Ok -> "${item.title}\n${text(answer.value)}"
                }
        }
    }

    private fun text(lyrics: Lyrics) =
        when (lyrics) {
            is Lyrics.Synced ->
                lyrics.lines.joinToString("\n") { "${it.startMs / 1000} s  ${it.text}" }
            is Lyrics.Plain -> lyrics.text
            Lyrics.Instrumental -> "Instrumental"
        }
}

internal fun LazyListScope.onlineSection(trial: OnlineTrial, liked: Set<ItemId>) {
    val engine = trial.engine
    item { Title("Online") }
    item {
        val state by engine.player.state.collectAsState()
        val track = state.current?.item
        Buttons {
            Button(trial::loadHome) { Text("Home") }
            TextButton({ track?.let(engine.player::playRadio) }, enabled = track != null) {
                Text("Radio from this track")
            }
            TextButton({ track?.let(trial::loadLyrics) }, enabled = track != null) {
                Text("Its lyrics")
            }
            if (trial.home.loading) Text("Loading…")
            trial.home.problems.forEach { Text("${it.plugin}: ${it.problem}") }
        }
    }
    if (trial.lyrics.isNotEmpty()) item { Text(trial.lyrics, Modifier.padding(horizontal = 16.dp)) }
    trial.home.rows.forEachIndexed { index, row ->
        item { Title(row.title) }
        val (tracks, others) = row.items.partition { it.kind == Kind.TRACK }
        tracks("home $index", tracks, liked, trial)
        items(others, key = { "home $index ${it.id.value}" }) { Line(it.title, it.kind.name) }
    }

    item { Title("Which one is it?") }
    item {
        val questions by engine.library.questions.collectAsState()
        if (questions.isEmpty()) Line("No question", "Nothing is doubtful")
        for (question in questions) Column {
            fun answer(choice: Item?) {
                trial.edit { engine.library.answer(question.item.id, choice) }
            }
            Line(question.item.title, about(question.item)) {
                TextButton({ answer(null) }) { Text("None of them") }
            }
            for (choice in question.choices) Line("→ ${choice.title}", about(choice)) {
                TextButton({ answer(choice) }) { Text("This one") }
            }
        }
    }
}

private fun about(item: Item) =
    listOfNotNull(
            item.creators.joinToString { it.name }.ifEmpty { null },
            item.parent?.title,
            item.durationMs?.let { "${it / 1000} s" },
            item.source?.plugin,
        )
        .joinToString(" · ")
