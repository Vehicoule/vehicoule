package org.vehicoule.app.player

import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Item
import org.vehicoule.api.Lyrics
import org.vehicoule.api.LyricsVersion
import org.vehicoule.api.Online
import org.vehicoule.api.Problem
import org.vehicoule.app.Pickers
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.lyrics_unread
import org.vehicoule.app.settings.wordsOf

/** What the user changes in the lyrics of a track. It is done even if its sheet is closed. */
@Stable
internal class Corrections(
    private val online: Online,
    private val pick: Pickers,
    private val scope: CoroutineScope,
    private val say: suspend (StringResource) -> Unit,
) {
    private val oneAtATime = Mutex()

    suspend fun versions(item: Item): Answer<List<LyricsVersion>> = online.lyricsVersions(item)

    fun choose(item: Item, version: LyricsVersion, onDone: (Lyrics) -> Unit) {
        scope.launch { correct(onDone) { online.chooseLyrics(item, version) } }
    }

    fun move(item: Item, laterMs: Long, onDone: (Lyrics) -> Unit) {
        scope.launch { correct(onDone) { online.moveLyrics(item, laterMs) } }
    }

    /** The system asks which one. */
    fun open(item: Item, onDone: (Lyrics) -> Unit) {
        scope.launch {
            val file = pick.file() ?: return@launch
            correct(onDone, Res.string.lyrics_unread) { online.readLyrics(item, file) }
        }
    }

    /** In the order they were asked for: the last one stays. */
    private suspend fun correct(
        onDone: (Lyrics) -> Unit,
        notFound: StringResource = wordsOf(Problem.NOT_FOUND),
        change: suspend () -> Answer<Lyrics>,
    ) {
        val problem = oneAtATime.withLock {
            when (val done = change()) {
                is Answer.Ok -> return onDone(done.value)
                is Answer.Failed -> done.problem
            }
        }
        say(if (problem == Problem.NOT_FOUND) notFound else wordsOf(problem))
    }
}
