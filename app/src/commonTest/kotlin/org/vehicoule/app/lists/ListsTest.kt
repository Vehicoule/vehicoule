package org.vehicoule.app.lists

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Engine
import org.vehicoule.api.Marks
import org.vehicoule.api.Place
import org.vehicoule.api.Played
import org.vehicoule.api.Preferences
import org.vehicoule.api.Settings
import org.vehicoule.api.Status
import org.vehicoule.api.Theme
import org.vehicoule.api.Universe
import org.vehicoule.app.Pickers
import org.vehicoule.app.browse.Searches
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.demo.DemoItems
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.not_done
import org.vehicoule.app.shell.Places
import org.vehicoule.app.shell.Tab
import org.vehicoule.app.shell.newSearch

@OptIn(ExperimentalCoroutinesApi::class)
class ListsTest {
    private val engine = DemoEngine()
    private val places = Places()
    private val now = mutableStateOf<Now?>(null)
    private val tracks = DemoItems.tracks.take(3)
    private var undo = false
    private var asked = 0
    private val said = mutableListOf<StringResource>()

    private fun actions(scope: CoroutineScope, engine: Engine = this.engine) =
        Actions(
            engine,
            places,
            scope,
            mutableStateOf(Marks()),
            now,
            mutableStateOf(emptySet()),
            Searches(),
            { asked++ },
            Pickers({ null }, { null }),
        ) { what, _ ->
            said += what
            undo
        }

    private fun test(what: suspend TestScope.(Actions) -> Unit) = runTest { what(actions(this)) }

    @Test
    fun timesAreShort() {
        assertEquals("0:05", time(5_000))
        assertEquals("5:08", time(308_999))
        // Two of them a few milliseconds apart are the same length.
        assertEquals("0:35", wholeTime(34_990))
        assertEquals("0:35", wholeTime(35_030))
        assertEquals("1:02:03", time(3_723_000))
    }

    @Test
    fun aDayEndsAtMidnightWhereTheUserIs() {
        val hour = 3_600_000L
        val played = List(48) { Played(tracks[0], 1_800_000_000_000 - it * hour) }
        val days = byDay(played)
        assertEquals(played, days.values.flatten())
        // Two whole days touch three of them, unless the first one starts exactly at midnight.
        assertTrue(days.size in 2..3)
        assertEquals(days.keys.sortedDescending(), days.keys.toList())
    }

    @Test
    fun twoSettingsChangedAtOnceAreBothKept() = runTest {
        val slow =
            object : Settings by engine.settings {
                override suspend fun set(values: Preferences): Answer<Unit> {
                    delay(50)
                    return engine.settings.set(values)
                }
            }
        val actions =
            actions(
                this,
                object : Engine by engine {
                    override val settings = slow
                },
            )
        actions.set { copy(theme = Theme.DARK) }
        actions.set { copy(language = "fr") }
        advanceUntilIdle()
        assertEquals(Preferences(Theme.DARK, "fr"), slow.values.value)
    }

    @Test
    fun thePagesAreAskedAgainOnceAPluginIsTurnedOff() = runTest {
        val engine = DemoEngine(samples = true)
        val actions = actions(this, engine)
        backgroundScope.launch { actions.followSources() }
        val home = actions.browse(Place.Home(Universe.MUSIC))
        val search = actions.search(newSearch())
        search.field.edit { append("a") }
        search.submit()
        advanceUntilIdle()
        assertTrue(search.theirs.isNotEmpty())
        assertSame(home, actions.browse(Place.Home(Universe.MUSIC)))
        actions.sources.enable(engine.plugins.installed.value.first().info.id, false)
        advanceUntilIdle()
        runCurrent()
        assertNotSame(home, actions.browse(Place.Home(Universe.MUSIC)))
        // A source may answer in another language.
        val later = actions.browse(Place.Home(Universe.MUSIC))
        actions.set { copy(language = "fr") }
        advanceUntilIdle()
        runCurrent()
        assertNotSame(later, actions.browse(Place.Home(Universe.MUSIC)))
        // The words stay, and the sources are asked again once the page is back.
        assertEquals("a", search.asked)
        assertTrue(search.theirs.isEmpty())
        backgroundScope.launch { search.follow() }
        runCurrent()
        advanceUntilIdle()
        runCurrent()
        assertTrue(search.theirs.isNotEmpty())
    }

    @Test
    fun thePhoneIsToldOfADownload() = test { actions ->
        actions.download(tracks[0])
        assertEquals(1, asked)
    }

    @Test
    fun aHeartKeepsTheTrackAndTakingItBackDoesNotRemoveIt() = test { actions ->
        engine.library.save(tracks, false)
        actions.like(tracks[0], true)
        advanceUntilIdle()
        assertTrue(tracks[0].id in engine.library.marks.value.saved)
        actions.like(tracks[0], false)
        advanceUntilIdle()
        assertFalse(tracks[0].id in engine.library.marks.value.liked)
        assertTrue(tracks[0].id in engine.library.marks.value.saved)
    }

    @Test
    fun playGoesOnWithWhatWasPlaying() = test { actions ->
        actions.play(tracks, 1)
        actions.toggle(tracks, false)
        assertEquals(Status.PAUSED, engine.player.state.value.status)
        now.value = Now(tracks[1], false, true)
        actions.toggle(tracks, true)
        assertEquals(tracks[1], engine.player.state.value.current?.item)
        assertEquals(Status.PLAYING, engine.player.state.value.status)
        // Another album starts at its first track.
        val others = DemoItems.tracks.takeLast(2)
        actions.toggle(others, true)
        assertEquals(others[0], engine.player.state.value.current?.item)
    }

    @Test
    fun aTrackPlayedAloneGoesOnWithItsList() = test { actions ->
        fun queue() = engine.player.queue.value.entries.map { it.item }
        actions.play(listOf(tracks[1]), 0)
        now.value = Now(tracks[1], false, true)
        actions.toggle(tracks, true)
        assertEquals(tracks[1], engine.player.state.value.current?.item)
        assertEquals(tracks.drop(1), queue())
        // Once: what follows is there.
        actions.toggle(tracks, false)
        actions.toggle(tracks, true)
        assertEquals(tracks.drop(1), queue())
    }

    @Test
    fun aTrackPlayedAloneGoesOnWithItsAlbum() = test { actions ->
        fun queue() = engine.player.queue.value.entries.map { it.item }
        val track = DemoItems.tracks.first { it.parent != null }
        val album = DemoItems.albums.first { it.id == track.parent?.id }
        val whole = engine.library.details(album).first { !it.loading }.content.items
        actions.play(listOf(track), 0)
        now.value = Now(track, false, true)
        actions.toggle(album, emptyList(), true)
        // Something else was played before the album was known.
        actions.play(listOf(tracks[1]), 0)
        advanceUntilIdle()
        assertEquals(listOf(tracks[1]), queue())
        actions.play(listOf(track), 0)
        actions.toggle(album, emptyList(), true)
        advanceUntilIdle()
        assertEquals(whole.drop(whole.indexOfFirst { it.id == track.id }), queue())
    }

    @Test
    fun anEmptyNewListOpensAndADeletedOneCloses() = test { actions ->
        actions.create(Universe.MUSIC, "Mine", emptyList())
        advanceUntilIdle()
        val list = engine.library.lists(Universe.MUSIC).first().single { it.title == "Mine" }
        assertEquals(pageOf(list.id), places.pages.single().page)
        actions.delete(list)
        advanceUntilIdle()
        assertTrue(places.pages.isEmpty())
        assertNull(engine.library.lists(Universe.MUSIC).first().find { it.id == list.id })
    }

    @Test
    fun aDeletedListIsNowhereAnyMore() = test { actions ->
        engine.library.createList(Universe.MUSIC, "Mine", tracks)
        val list = engine.library.lists(Universe.MUSIC).first().single()
        // Under another page, in another tab, and one step forward.
        places.open(pageOf(list.id))
        places.open("other")
        places.choose(Tab.LIBRARY)
        places.open(pageOf(list.id))
        places.close()
        assertTrue(places.canGoForward)
        actions.delete(list)
        advanceUntilIdle()
        assertFalse(places.canGoForward)
        places.choose(Tab.HOME)
        // What opens next has a key of its own.
        places.open("next")
        assertEquals(listOf("other", "next"), places.pages.map { it.page })
        assertEquals(listOf(1, 2), places.pages.map { it.depth })
    }

    @Test
    fun aTrackTakenOutGoesBackWhereItWas() = test { actions ->
        val id = (engine.library.createList(Universe.MUSIC, "Mine", tracks) as Answer.Ok).value
        suspend fun entries() = engine.library.entries(id).first()
        undo = true
        actions.takeOut(id, entries()[1], entries().drop(2))
        advanceUntilIdle()
        assertEquals(tracks, entries().map { it.item })
        actions.takeOut(id, entries()[2], emptyList())
        advanceUntilIdle()
        assertEquals(tracks, entries().map { it.item })
        // The one after it is gone too: the next one tells the place.
        val before = entries()
        engine.library.removeFromList(setOf(before[1].id))
        actions.takeOut(id, before[0], before.drop(1))
        advanceUntilIdle()
        assertEquals(listOf(tracks[0], tracks[2]), entries().map { it.item })
        undo = false
        actions.takeOut(id, entries()[0], entries().drop(1))
        advanceUntilIdle()
        assertEquals(listOf(tracks[2]), entries().map { it.item })
    }

    @Test
    fun nothingIsSaidToBeDoneWithAnEmptyList() = test { actions ->
        engine.library.createList(Universe.MUSIC, "Empty")
        val list = engine.library.lists(Universe.MUSIC).first().single()
        actions.with(list, actions::next)
        advanceUntilIdle()
        assertEquals(listOf(Res.string.not_done), said)
    }

    @Test
    fun anAlbumGoesOnWithItsTrackOrPlaysWhole() = test { actions ->
        val album = DemoItems.albums[0]
        val inside = DemoItems.tracks.filter { it.parent?.id == album.id }
        // Only its first tracks are known yet.
        actions.toggle(album, inside.take(1), true)
        assertEquals(inside, engine.player.queue.value.entries.map { it.item })
        actions.play(tracks, 1)
        now.value = Now(tracks[1], true, true)
        actions.toggle(album, tracks, true)
        assertEquals(tracks, engine.player.queue.value.entries.map { it.item })
        // The album of the one that is paused is not read again from its start.
        val played = tracks[1]
        val its = DemoItems.albums.first { it.id == played.parent?.id }
        actions.toggle(its, emptyList(), true)
        assertEquals(tracks, engine.player.queue.value.entries.map { it.item })
    }
}
