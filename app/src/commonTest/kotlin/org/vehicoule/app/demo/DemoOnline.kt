package org.vehicoule.app.demo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.vehicoule.api.Answer
import org.vehicoule.api.Category
import org.vehicoule.api.Found
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.LyricsVersion
import org.vehicoule.api.Next
import org.vehicoule.api.Online
import org.vehicoule.api.Page
import org.vehicoule.api.Place
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Problem
import org.vehicoule.api.Row
import org.vehicoule.api.Source
import org.vehicoule.api.Universe

/** Two made-up sources. The second one does not answer at first, for Explore or a search. */
internal class DemoOnline : Online {
    override val connected = MutableStateFlow(true)
    private var asked = 0
    private var looked = 0

    override fun search(text: String, universe: Universe, kinds: Set<Kind>): Flow<Found> = flow {
        emit(Found(loading = true))
        delay(WAIT)
        val silent = PluginProblem("Demo Radio", Problem.PLUGIN_FAILED).takeIf { looked++ == 0 }
        val items =
            (DemoItems.all + DemoItems.persons).filter {
                it.universe == universe && (kinds.isEmpty() || it.kind in kinds)
            }
        emit(Found(ItemList(items), problems = listOfNotNull(silent)))
    }

    override fun page(place: Place): Flow<Page> =
        when (place) {
            is Place.Home -> home(place.universe)
            is Place.Explore -> explore(place.universe)
            is Place.Inside -> inside(place)
        }

    private fun home(universe: Universe) = flow {
        if (universe != Universe.MUSIC) return@flow emit(Page())
        val first = Row("Nouveautés", albums(3), more(universe, "Nouveautés"))
        emit(Page(listOf(first), loading = true))
        delay(WAIT)
        emit(
            Page(
                listOf(
                    first,
                    Row("Titres du moment", tracks(7), more(universe, "Titres du moment")),
                    Row("", DemoItems.persons),
                ),
                next = Next("1"),
            ),
        )
    }

    private fun explore(universe: Universe) = flow {
        if (universe != Universe.MUSIC) return@flow emit(Page())
        emit(Page(loading = true))
        delay(WAIT)
        val silent = PluginProblem("Demo Radio", Problem.PLUGIN_FAILED).takeIf { asked++ == 0 }
        val charts = Row("Classement", tracks(1), more(universe, "Classement"))
        emit(
            Page(
                listOf(charts, Row("Toutes les sorties", albums(0), more(universe, "Sorties"))),
                GENRES.mapIndexed { i, genre ->
                    Category(
                        more(universe, genre),
                        DemoItems.albums[i % 11].cover.takeIf { i % 5 != 4 },
                    )
                },
                problems = listOfNotNull(silent),
            ),
        )
    }

    private fun inside(place: Place.Inside) = flow {
        emit(Page(loading = true))
        delay(WAIT)
        val items =
            if (place.title.startsWith("T") || place.title == "Classement") tracks(0) else albums(0)
        emit(Page(listOf(Row(place.title, items))))
    }

    override suspend fun more(next: Next) = Answer.Ok(ItemList(emptyList()))

    override suspend fun morePage(next: Next): Answer<Page> {
        delay(WAIT)
        val page = next.value.toInt()
        val row = Row("Mix $page", albums(page * 2))
        return Answer.Ok(Page(listOf(row), next = Next("${page + 1}").takeIf { page < 6 }))
    }

    private val lyrics = mutableMapOf<ItemId, Lyrics>()

    /** The third track of each album has none. */
    override suspend fun lyrics(item: Item): Answer<Lyrics> {
        val words = lyrics[item.id] ?: SYNCED.lines(0).takeIf { item.number != 3 }
        return if (words == null) Answer.Failed(Problem.NOT_FOUND) else Answer.Ok(words)
    }

    override suspend fun lyricsVersions(item: Item): Answer<List<LyricsVersion>> {
        delay(WAIT)
        val now = lyrics[item.id]
        return Answer.Ok(
            listOf(SYNCED, LIVE, PLAIN).map {
                it.copy(current = if (now is Lyrics.Plain) it == PLAIN else it == SYNCED)
            },
        )
    }

    override suspend fun chooseLyrics(item: Item, version: LyricsVersion): Answer<Lyrics> =
        keep(item, if (version.synced) version.lines(0) else Lyrics.Plain(version.text))

    override suspend fun readLyrics(item: Item, file: ByteArray): Answer<Lyrics> =
        keep(item, Lyrics.Plain(file.decodeToString()))

    override suspend fun moveLyrics(item: Item, laterMs: Long): Answer<Lyrics> =
        keep(item, SYNCED.lines(laterMs))

    private fun keep(item: Item, words: Lyrics): Answer<Lyrics> {
        lyrics[item.id] = words
        return Answer.Ok(words)
    }

    private fun more(universe: Universe, title: String) =
        Place.Inside(universe, title, Source("demo", title))

    private fun albums(from: Int) = DemoItems.albums.drop(from) + DemoItems.albums.take(from)

    /** One of each album, so that their covers differ. */
    private fun tracks(from: Int) =
        albums(from).mapIndexedNotNull { i, album ->
            DemoItems.tracks.filter { it.parent?.id == album.id }.getOrNull(i % 6)
        }
}

private const val WAIT = 400L

private val SYNCED =
    LyricsVersion(
        "A song that does not exist",
        listOf("Demo"),
        222_000,
        synced = true,
        List(20) { "Line ${it + 1} of a song that does not exist" }.joinToString("\n"),
    )
private val LIVE = SYNCED.copy(title = "A song that does not exist (Live)", durationMs = 238_000)
private val PLAIN =
    SYNCED.copy(
        synced = false,
        text =
            SYNCED.text.lines().chunked(4).joinToString("\n\n") { verse ->
                verse.joinToString("\n") { "$it, and goes on" }
            },
    )

/** One line every four seconds, a word every 300 ms. */
private fun LyricsVersion.lines(laterMs: Long) =
    Lyrics.Synced(
        text.lines().mapIndexed { i, line ->
            val start = i * 4_000L + laterMs
            val words = line.split(" ").mapIndexed { j, it -> Lyrics.Word(start + j * 300, it) }
            Lyrics.Line(start, line, words)
        },
        laterMs,
    )

private val GENRES =
    listOf(
        "Électronique",
        "Jazz",
        "Rock",
        "Ambient",
        "Folk",
        "Swing",
        "Classique",
        "Calme",
        "Hip-hop",
        "Pop",
        "Musiques du monde",
        "Bandes originales",
    )
