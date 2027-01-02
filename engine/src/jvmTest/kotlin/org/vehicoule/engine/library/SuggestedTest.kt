package org.vehicoule.engine.library

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Creator
import org.vehicoule.api.Parent
import org.vehicoule.api.Reason
import org.vehicoule.api.Universe
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

class SuggestedTest {
    private val env = LibraryFixture()
    private val today = 1_000 * DAY_MS

    @AfterTest fun clean() = env.close()

    private fun ago(days: Int) = today - days * DAY_MS

    private fun songs(
        count: Int,
        person: String,
        album: String = "$person-album",
        plays: Int = 0,
        lastMs: Long = 0,
        year: Int? = null,
        liked: Boolean = false,
    ) =
        List(count) {
            val lately = if (lastMs >= ago(90)) plays else 0
            Owned("$album-$it", album, person, year, savedMs = 1, liked, plays, lately, lastMs)
        }

    private fun album(id: String, person: String, savedMs: Long? = 1, year: Int? = null) =
        Owned(id, person = person, year = year, savedMs = savedMs)

    private fun Choices.row(reason: Reason) = rows.find { it.reason == reason }

    private fun Choices.mix(reason: Reason) = mixes.filter { it.reason == reason }

    @Test
    fun `nothing is proposed out of nothing`() {
        val none = choose(emptyList(), emptyList(), today)
        assertNull(none.album)
        assertEquals(0, none.mixes.size + none.rows.size)
    }

    @Test
    fun `the album is one to hear again or to discover, else one played often, else any`() {
        val old = album("old", "a")
        val new = album("new", "b")
        val often = album("often", "c")
        val oldSongs = songs(2, "a", "old", plays = 2, lastMs = ago(31))
        val oftenSongs = songs(2, "c", "often", plays = 2, lastMs = ago(1))
        val onceSongs = songs(2, "c", "often", plays = 1, lastMs = ago(1))
        fun of(tracks: List<Owned>, vararg albums: Owned, day: Long = today) =
            choose(tracks, albums.toList(), day).album?.let { it.reason to it.ids.single() }
        assertEquals(
            setOf(Reason.FORGOTTEN to "old", Reason.NEVER_PLAYED to "new"),
            (0..9)
                .map { of(oldSongs + oftenSongs, often, new, old, day = today + it * DAY_MS) }
                .toSet(),
        )
        assertEquals(Reason.FORGOTTEN to "old", of(oldSongs + oftenSongs, often, old))
        assertEquals(Reason.NEVER_PLAYED to "new", of(oftenSongs, often, new))
        assertEquals(Reason.OFTEN to "often", of(oftenSongs, often))
        assertEquals(Reason.KEPT to "often", of(onceSongs, often))
    }

    @Test
    fun `an album without a known track is there only if something can open it`() {
        val lost = Owned("lost", savedMs = 1, gone = true)
        assertNull(choose(emptyList(), listOf(lost), today).album)
        val known = Owned("known", savedMs = 1)
        assertEquals(listOf("known"), choose(emptyList(), listOf(lost, known), today).album?.ids)
    }

    @Test
    fun `an album is there when one of its tracks or itself can be opened`() {
        val lost = Owned("song", "a", savedMs = 1, gone = true)
        fun of(gone: Boolean, vararg tracks: Owned) =
            choose(tracks.toList(), listOf(Owned("a", savedMs = 1, gone = gone)), today).album
        assertNull(of(gone = true, lost))
        assertEquals(listOf("a"), of(gone = false, lost)?.ids)
        assertEquals(listOf("a"), of(gone = true, lost, Owned("other", "a", savedMs = 1))?.ids)
    }

    @Test
    fun `the first day stays as it was, and ends`() {
        fun songs(count: Int, savedMs: Long, gone: Boolean = false) =
            List(count) { Owned("$savedMs-$it", savedMs = savedMs, liked = true, gone = gone) }
        fun liked(tracks: List<Owned>, day: Long) =
            choose(tracks, emptyList(), day).mix(Reason.LIKED).singleOrNull()?.ids?.size
        val first = songs(8, today + 1)
        assertEquals(8, liked(first, today))
        // Seen again the day after, with what came since.
        assertEquals(8, liked(first + songs(5, today + DAY_MS + 1), today))
        // What cannot be played does not make it an old library.
        assertEquals(8, liked(first + songs(1, today - 1, gone = true), today))
        // One played before today does.
        val heard = Owned("heard", plays = 1, lastMs = today - 1)
        assertNull(liked(first + heard, today))
    }

    @Test
    fun `a track played before and kept today waits for tomorrow in what is kept`() {
        val kept = List(7) { Owned("$it", year = 1994, savedMs = 1, liked = true) }
        val now = Owned("now", year = 1994, savedMs = today + 1, plays = 1, lastMs = ago(1))
        val one = Owned("one", liked = true, plays = 1, lastMs = ago(1))
        fun decades(day: Long) = choose(kept + now + one, emptyList(), day).mix(Reason.DECADE).size
        assertEquals(0, decades(today))
        assertEquals(1, decades(today + DAY_MS))
    }

    @Test
    fun `what comes today waits for tomorrow, except among the last added and the first day`() {
        val old = songs(7, "a", liked = true)
        val now = Owned("now", "a-album", "a", savedMs = today + 1, liked = true)
        val albums = listOf(album("x", "b"), album("y", "b"), album("new", "b", today + 1))
        val choices = choose(old + now, albums, today)
        assertEquals(0, choices.mixes.size)
        assertEquals("new", choices.row(Reason.ADDED)?.ids?.first())
        assertEquals(listOf("new"), choose(listOf(now), albums.takeLast(1), today).album?.ids)
    }

    @Test
    fun `two neighbours look different when it is possible`() {
        val tracks =
            listOf("a", "b", "c").flatMap {
                songs(1, it, "$it-heard", plays = 1, lastMs = ago(2))
            }
        val albums =
            listOf("a", "b", "c").flatMap { by -> (1..4).map { album("$by$it", by) } } +
                album("a-heard", "a")
        assertEquals(
            listOf(Reason.SAME_PEOPLE, Reason.PEOPLE, Reason.ADDED),
            choose(tracks, albums, today).rows.map { it.reason },
        )
        // Lines, covers, lines: covers first would leave the two others side by side.
        val old = List(6) { Owned("$it", "a${it / 2}", "a", plays = 3, lastMs = ago(200)) }
        val heard = Owned("heard", "a3", "a", plays = 1, lastMs = ago(2))
        val theirs = List(4) { Owned("a$it", person = "a") }
        assertEquals(
            listOf(Reason.NOW, Reason.SAME_PEOPLE, Reason.FORGOTTEN),
            choose(old + heard, theirs, today).rows.map { it.reason },
        )
    }

    @Test
    fun `an album nothing is kept of is not proposed`() {
        val choices = choose(songs(8, "a"), listOf(album("seen", "a", savedMs = null)), today)
        assertNull(choices.album)
    }

    @Test
    fun `what nothing can open is left out, and an album with it`() {
        fun gone(id: String) = Owned(id, "gone", "a", savedMs = 1, liked = true, gone = true)
        val here = songs(8, "a", "here", liked = true)
        val albums =
            listOf(Owned("gone", person = "a", savedMs = 1, gone = true), album("here", "a"))
        val choices = choose(here + gone("x") + gone("y"), albums, today)
        assertEquals(listOf("here"), choices.album?.ids)
        assertEquals(here.map { it.id }.toSet(), choices.mix(Reason.LIKED).single().ids.toSet())
    }

    @Test
    fun `mixes go around a person, a decade, the likes and what was never played`() {
        val heard = songs(8, "a", plays = 1, lastMs = ago(2), liked = true)
        val never = songs(9, "b", "nineties")
        val wrong = songs(8, "c", "wrong", year = 9, plays = 1, lastMs = ago(300))
        val albums = listOf(album("nineties", "b", year = 1994))
        val choices = choose(heard + never, albums, today)
        assertEquals(1, choose(never + wrong, albums, today).mix(Reason.DECADE).size)
        assertEquals("a", choices.mix(Reason.PERSON).single().from)
        assertEquals(heard.map { it.id }.toSet(), choices.mix(Reason.LIKED).single().ids.toSet())
        assertEquals(1990, choices.mix(Reason.DECADE).single().decade)
        assertEquals(9, choices.mix(Reason.NEVER_PLAYED).single().ids.size)
        assertEquals(4, choices.mixes.size)
    }

    @Test
    fun `a mix takes eight tracks at least and fifty at most`() {
        assertEquals(0, choose(songs(7, "a", liked = true), emptyList(), today).mixes.size)
        // One alone does not make a carousel.
        val one =
            songs(8, "a", liked = true, plays = 1, lastMs = ago(2)).map {
                Owned(it.id, savedMs = 1, liked = true, plays = 1, lastMs = it.lastMs)
            }
        assertEquals(0, choose(one, emptyList(), today).mixes.size)
        val many = choose(songs(80, "a", liked = true), emptyList(), today)
        assertEquals(50, many.mix(Reason.LIKED).single().ids.toSet().size)
    }

    @Test
    fun `the day draws the order, and a new track does not move the others`() {
        val songs = songs(30, "a", liked = true)
        fun liked(tracks: List<Owned>, day: Long) =
            choose(tracks, emptyList(), day).mix(Reason.LIKED).single().ids
        assertEquals(liked(songs, today), liked(songs.reversed(), today))
        assertNotEquals(liked(songs, today), liked(songs, today + DAY_MS))
        val more = liked(songs + songs(1, "b", liked = true), today)
        assertEquals(liked(songs, today), more - "b-album-0")
    }

    @Test
    fun `after an album come the others of the same person, when there are some`() {
        val tracks =
            songs(1, "a", "a1", plays = 1, lastMs = ago(3)) +
                songs(1, "b", "b1", plays = 1, lastMs = ago(1))
        val albums = (1..4).map { album("a$it", "a") } + (1..2).map { album("b$it", "b") }
        val row = choose(tracks, albums, today).row(Reason.SAME_PEOPLE)
        assertEquals("a1", row?.from)
        assertEquals(setOf("a2", "a3", "a4"), row?.ids?.toSet())
    }

    @Test
    fun `tracks for now are of each person in turn, and not heard this week`() {
        val tracks =
            songs(1, "a", "a1", plays = 1, lastMs = ago(1)) +
                songs(3, "a", "a2") +
                songs(1, "b", "b1", plays = 1, lastMs = ago(2)) +
                songs(3, "b", "b2") +
                songs(3, "gone", plays = 1, lastMs = ago(60))
        val ids = choose(tracks, emptyList(), today).row(Reason.NOW)?.ids.orEmpty()
        assertEquals(
            listOf("a2", "b2", "a2", "b2", "a2", "b2"),
            ids.map { it.substringBefore('-') },
        )
    }

    @Test
    fun `people are the most played, of the last months first`() {
        val tracks =
            songs(1, "before", plays = 50, lastMs = ago(200)) +
                songs(1, "some", plays = 2, lastMs = ago(3)) +
                // Played much, but once only these last months.
                Owned("tired", person = "tired", plays = 99, lately = 1, lastMs = ago(3)) +
                songs(1, "most", plays = 9, lastMs = ago(3)) +
                songs(1, "never")
        val people = choose(tracks, emptyList(), today).row(Reason.PEOPLE)
        assertEquals(listOf("most", "some", "tired", "before"), people?.ids)
    }

    @Test
    fun `what was loved comes back after six months, what was added last comes first`() {
        val tracks =
            songs(4, "a", "loved", plays = 3, lastMs = ago(200)) +
                songs(4, "b", "once", plays = 1, lastMs = ago(200)) +
                songs(4, "c", "fresh", plays = 3, lastMs = ago(100))
        val albums = listOf(album("x", "a", 10), album("y", "a", 30), album("z", "a", 20))
        val choices = choose(tracks, albums, today)
        assertTrue(choices.row(Reason.FORGOTTEN)!!.ids.all { it.startsWith("loved") })
        assertEquals(listOf("y", "z", "x"), choices.row(Reason.ADDED)?.ids)
    }

    @Test
    fun `what is done today changes nothing before tomorrow`() = runBlocking {
        val ana = person("ana", "Ana")
        val by = listOf(Creator("Ana", ana.id))
        val albums = (1..4).map { album("album-$it", "Album $it", by) }
        val tracks = albums.map { track("in-${it.id.value}", "Song", by, Parent(it.title, it.id)) }
        env.clock = today - 1
        env.database.use {
            keep(ana)
            for (item in albums + tracks) keep(item)
        }
        for (track in tracks) env.setDownload(track.id, "done", 1)
        env.library.save(albums + tracks, true)
        suspend fun on(day: Long) = env.library.suggestions(Universe.MUSIC, day).first()

        val before = on(today)
        assertEquals(Reason.NEVER_PLAYED, before.album?.reason)
        assertEquals(listOf(Reason.ADDED), before.rows.map { it.reason })

        env.clock = today + 1
        env.database.use { recordPlay(tracks[0].id, today + 1, 60_000) }
        env.library.like(tracks[1], true)
        assertEquals(before, on(today))

        val after = on(today + DAY_MS).rows.first()
        assertEquals(Reason.SAME_PEOPLE to albums[0].id, after.reason to after.from?.id)
        assertEquals(albums.drop(1).map { it.id }.toSet(), after.items.map { it.id }.toSet())
    }
}
