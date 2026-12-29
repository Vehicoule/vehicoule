package org.vehicoule.engine.library

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.vehicoule.api.FolderState
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.recordPlay

class FoldersTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    private suspend fun saved(kind: Kind) =
        env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(kind)).first()

    private suspend fun awaitState(state: FolderState) =
        env.library.folders.await { it.singleOrNull()?.state == state }.single()

    @Test
    fun `addFolder writes and scans before returning and adding a known folder scans it again`() =
        runBlocking {
            env.device.put("/music", "a.mp3", Tags("First", durationMs = 120_000))
            env.library.addFolder("/music", "Music")

            assertEquals(listOf("First"), saved(Kind.TRACK).map { it.title })
            val folder = awaitState(FolderState.READY)
            assertEquals("/music", folder.location)
            assertEquals("Music", folder.name)
            assertEquals(1, folder.files)

            env.device.put("/music", "b.mp3", Tags("Second", durationMs = 130_000))
            env.library.addFolder("/music", "Music")

            assertEquals(setOf("First", "Second"), saved(Kind.TRACK).map { it.title }.toSet())
            assertEquals(1, env.library.folders.await { it.singleOrNull()?.files == 2 }.size)
        }

    @Test
    fun `scan runs folders one after the other and coalesces waiting calls without overlapping`() =
        runBlocking {
            env.device.put("/a", "1.mp3", Tags("A1", durationMs = 100_000))
            env.device.put("/b", "1.mp3", Tags("B1", durationMs = 100_000))
            env.library.addFolder("/a", "A")
            env.library.addFolder("/b", "B")

            env.device.listCalls.set(0)
            env.device.maxActiveLists.set(0)
            val order = mutableListOf<String>()
            env.device.onList = { folder ->
                synchronized(order) { order += folder }
                repeat(3) { yield() }
            }
            env.library.scan()
            assertEquals(1, env.device.maxActiveLists.get())
            assertEquals(setOf("/a", "/b"), order.toSet())
            assertEquals(2, order.size)

            env.library.removeFolder("/b")
            env.device.put("/a", "2.mp3", Tags("A2", durationMs = 110_000))
            env.device.listCalls.set(0)
            env.device.maxActiveLists.set(0)
            val inFirstTags = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val blockedOnce = AtomicBoolean(false)
            env.device.onList = null
            env.device.onTags = { _, _ ->
                if (blockedOnce.compareAndSet(false, true)) {
                    inFirstTags.complete(Unit)
                    releaseFirst.await()
                }
            }

            val s1 = async(start = CoroutineStart.UNDISPATCHED) { env.library.scan() }
            withTimeout(5_000) { inFirstTags.await() }

            env.device.put("/a", "3.mp3", Tags("A3", durationMs = 120_000))
            val s2 = async(start = CoroutineStart.UNDISPATCHED) { env.library.scan() }
            val s3 = async(start = CoroutineStart.UNDISPATCHED) { env.library.scan() }
            // Drain any pre-lock DB read before releasing scan #1.
            env.database.use {}
            releaseFirst.complete(Unit)

            withTimeout(5_000) {
                s1.await()
                s2.await()
                s3.await()
            }
            assertEquals(1, env.device.maxActiveLists.get())
            // Scan #1 plus one coalesced follow-up pass for both waiting callers.
            assertEquals(2, env.device.listCalls.get())
            assertEquals(setOf("A1", "A2", "A3"), saved(Kind.TRACK).map { it.title }.toSet())
        }

    @Test
    fun `a write that fails makes the folder FAILED, and the next scan repairs it`() = runBlocking {
        env.exec("CREATE TRIGGER full BEFORE INSERT ON file BEGIN SELECT RAISE(ABORT, 'full'); END")
        env.device.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
        env.library.addFolder("/m", "Music")
        assertEquals(0, awaitState(FolderState.FAILED).files)

        env.exec("DROP TRIGGER full")
        env.library.scan()
        assertEquals(1, awaitState(FolderState.READY).files)
    }

    @Test
    fun `folders shows SCANNING while running, then READY, ACCESS_LOST or FAILED with present count`() =
        runBlocking {
            env.device.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
            env.device.put("/m", "2.mp3", Tags("Two", durationMs = 110_000))
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            env.device.onList = {
                entered.complete(Unit)
                release.await()
            }

            val adding = async { env.library.addFolder("/m", "Music") }
            withTimeout(5_000) { entered.await() }
            assertEquals(FolderState.SCANNING, awaitState(FolderState.SCANNING).state)
            release.complete(Unit)
            withTimeout(5_000) { adding.await() }
            assertEquals(2, awaitState(FolderState.READY).files)

            env.device.onList = null
            env.device.lost += "/m"
            env.library.scan()
            assertEquals(FolderState.ACCESS_LOST, awaitState(FolderState.ACCESS_LOST).state)

            env.device.lost.clear()
            env.device.failed["/m"] = IllegalStateException("disk error")
            env.library.scan()
            assertEquals(FolderState.FAILED, awaitState(FolderState.FAILED).state)

            env.device.failed.clear()
            env.device.remove("/m", "2.mp3")
            env.library.scan()
            assertEquals(1, awaitState(FolderState.READY).files)
        }

    @Test
    fun `files appear in live batches of 64 while scanning`() = runBlocking {
        repeat(130) { i ->
            env.device.put(
                "/big",
                "t$i.mp3",
                Tags("Song $i", durationMs = 60_000L + i),
                bytes = 2_000L + i,
            )
        }
        val secondBatch = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        env.device.onTags = { _, call ->
            if (call > 64) {
                secondBatch.complete(Unit)
                release.await()
            }
        }

        val adding = async { env.library.addFolder("/big", "Big") }
        withTimeout(5_000) { secondBatch.await() }

        val midTracks =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).await {
                it.size >= 64
            }
        assertEquals(64, midTracks.size)
        assertEquals(FolderState.SCANNING, env.library.folders.value.single().state)

        release.complete(Unit)
        withTimeout(10_000) { adding.await() }

        val finalTracks =
            env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).await {
                it.size == 130
            }
        assertEquals(130, finalTracks.size)
        assertEquals(130, awaitState(FolderState.READY).files)
    }

    @Test
    fun `ACCESS_LOST, FAILED and incomplete listings preserve library items and change only availability`() =
        runBlocking {
            env.device.put("/m", "1.mp3", Tags("One", durationMs = 100_000))
            env.device.put("/m", "2.mp3", Tags("Two", durationMs = 110_000))
            env.library.addFolder("/m", "Music")

            val tracks = saved(Kind.TRACK)
            val one = tracks.single { it.title == "One" }
            val two = tracks.single { it.title == "Two" }
            env.library.like(one, true)

            // Incomplete listing omitting file 2 must not declare it missing or unavailable.
            env.device.remove("/m", "2.mp3")
            env.device.incomplete += "/m"
            env.library.scan()
            val afterIncomplete = env.library.marks.await { one.id in it.liked }
            assertFalse(two.id in afterIncomplete.unavailable)
            assertEquals(setOf(one.id, two.id), afterIncomplete.saved)

            // Put file 2 back, then lose access.
            env.device.incomplete.clear()
            env.device.put("/m", "2.mp3", Tags(title = "Two", durationMs = 110_000))
            env.device.lost += "/m"
            env.library.scan()
            val afterLost =
                env.library.marks.await { one.id in it.unavailable && two.id in it.unavailable }
            assertEquals(setOf(one.id, two.id), afterLost.saved)
            assertTrue(one.id in afterLost.liked)

            // Generic failure keeps the same behavior.
            env.device.lost.clear()
            env.device.failed["/m"] = RuntimeException("io")
            env.library.scan()
            val afterFailed = env.library.marks.await { one.id in it.unavailable }
            assertEquals(setOf(one.id, two.id), afterFailed.saved)
            assertTrue(one.id in afterFailed.liked)

            // Recovery restores availability without losing likes.
            env.device.failed.clear()
            env.library.scan()
            val recovered =
                env.library.marks.await { one.id !in it.unavailable && two.id !in it.unavailable }
            assertTrue(one.id in recovered.liked)
        }

    @Test
    fun `an unchanged file is not read again and a missing one becomes present again`() =
        runBlocking {
            repeat(10) { i ->
                env.device.put(
                    "/m",
                    "s$i.mp3",
                    Tags(title = "Song $i", durationMs = 80_000L + i),
                    bytes = 3_000L + i,
                    modifiedAtMs = 5_000L + i,
                )
            }
            env.library.addFolder("/m", "Music")
            assertEquals(10, env.device.tagCalls.getAndSet(0))

            env.library.scan()
            assertEquals(0, env.device.tagCalls.get())

            // Delete s0, scan to mark it missing, then put it back unchanged.
            val first =
                env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first().single {
                    it.title == "Song 0"
                }
            env.device.remove("/m", "s0.mp3")
            env.library.scan()
            env.library.marks.await { first.id in it.unavailable }

            env.device.tagCalls.set(0)
            env.device.put(
                "/m",
                "s0.mp3",
                Tags(title = "Song 0", durationMs = 80_000L),
                bytes = 3_000L,
                modifiedAtMs = 5_000L,
            )
            env.library.scan()
            assertEquals(0, env.device.tagCalls.get())
            val marks = env.library.marks.await { first.id !in it.unavailable }
            assertFalse(first.id in marks.unavailable)
        }

    @Test
    fun `removeFolder stops an active scan and forgets its files`() = runBlocking {
        env.device.put("/slow", "1.mp3", Tags(title = "Slow", durationMs = 100_000))
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        env.device.onList = {
            started.complete(Unit)
            never.await()
        }

        val adding = async { env.library.addFolder("/slow", "Slow") }
        withTimeout(5_000) { started.await() }

        env.library.removeFolder("/slow")
        withTimeout(5_000) { adding.await() }

        val folders = env.library.folders.await { it.isEmpty() }
        assertEquals(emptyList(), folders)
        assertEquals(emptyList(), env.library.shelf(Shelf.SAVED, Universe.MUSIC).first())
        val fileRows =
            env.query("SELECT location FROM file WHERE folder = ?", "/slow") { it.getString(0) }
        assertEquals(emptyList(), fileRows)
    }

    @Test
    fun `removeFolder deletes untouched items and keeps touched or backed ones without saving`() =
        runBlocking {
            env.device.put(
                "/m",
                "plain.mp3",
                Tags("Plain", "Gone Artist", "Gone Album", durationMs = 100_000),
            )
            env.device.put(
                "/m",
                "empty-alb.mp3",
                Tags("Orphan Track", album = "Empty Liked Album", durationMs = 100_500),
            )
            env.device.put(
                "/m",
                "empty-per.mp3",
                Tags("Solo Track", "Empty Liked Artist", durationMs = 100_800),
            )
            for ((i, name) in
                listOf(
                        "Liked",
                        "Finished",
                        "Listed",
                        "Played",
                        "Progress",
                        "Queued",
                        "Sourced",
                        "Downloaded",
                    )
                    .withIndex()) {
                env.device.put("/m", "$name.mp3", Tags(name, durationMs = 101_000L + i * 1_000L))
            }
            env.device.put(
                "/m",
                "shared.mp3",
                Tags("Shared", "Shared Artist", durationMs = 109_000),
            )
            env.device.put(
                "/other",
                "other.mp3",
                Tags("Other", "Shared Artist", durationMs = 110_000),
            )

            env.library.addFolder("/m", "Main")
            env.library.addFolder("/other", "Other")

            val tracks =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
                    .first()
                    .associateBy { it.title }
            val albums =
                env.library
                    .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.ALBUM))
                    .first()
                    .associateBy { it.title }
            val plain = tracks.getValue("Plain")
            val liked = tracks.getValue("Liked")
            val finished = tracks.getValue("Finished")
            val listed = tracks.getValue("Listed")
            val played = tracks.getValue("Played")
            val progress = tracks.getValue("Progress")
            val queued = tracks.getValue("Queued")
            val sourced = tracks.getValue("Sourced")
            val downloaded = tracks.getValue("Downloaded")
            val shared = tracks.getValue("Shared")
            val goneAlbum = albums.getValue("Gone Album")
            val likedAlbum = albums.getValue("Empty Liked Album")
            val gonePerson = checkNotNull(plain.creators.single().person)
            val likedPerson = checkNotNull(tracks.getValue("Solo Track").creators.single().person)
            val sharedPerson = checkNotNull(shared.creators.single().person)

            env.library.like(liked, true)
            env.library.like(likedAlbum, true)
            env.library.like(person(likedPerson.value, "Empty Liked Artist"), true)
            env.library.finish(listOf(finished), true)
            val list = env.library.createList(Universe.MUSIC, "Keep", listOf(listed))
            env.database.use {
                recordPlay(played.id, env.clock - 1_000L, 60_000L)
                sourceQueries.put("north", "src1", sourced.id.value, "origin")
            }
            env.setProgress(progress.id, 20_000L, 0.2, env.clock)
            env.setQueueEntry("q1", queued.id)
            env.setDownload(downloaded.id, "done", env.clock)
            env.setFolderAndFile("/other", "/other/shared-copy.mp3", shared.id)

            env.library.removeFolder("/m")

            suspend fun exists(id: String) =
                env.database.use { itemQueries.exists(id).executeAsOne() }

            // Untouched tracks, empty album and empty person are deleted.
            for (id in
                listOf(
                    plain.id,
                    tracks.getValue("Orphan Track").id,
                    tracks.getValue("Solo Track").id,
                    goneAlbum.id,
                    gonePerson,
                )) {
                assertFalse(exists(id.value), "deleted ${id.value}")
            }

            // Touched items (including liked empty album and liked empty person) stay, no longer
            // saved.
            val marks = env.library.marks.await { liked.id !in it.saved && plain.id !in it.saved }
            for (kept in listOf(liked, finished, listed, played, progress, queued)) {
                assertTrue(exists(kept.id.value), "kept ${kept.title}")
                assertFalse(kept.id in marks.saved, "unsaved ${kept.title}")
            }
            assertTrue(liked.id in marks.liked)
            assertTrue(finished.id in marks.finished)
            assertEquals(listOf(listed.id), env.library.entries(list).first().map { it.item.id })
            assertTrue(
                exists(likedAlbum.id.value) &&
                    likedAlbum.id !in marks.saved &&
                    likedAlbum.id in marks.liked,
            )
            assertTrue(exists(likedPerson.value) && likedPerson in marks.liked)

            // Items still backed by a source, download or another folder stay saved.
            for (backed in listOf(sourced, downloaded, shared)) {
                assertTrue(
                    exists(backed.id.value) && backed.id in marks.saved,
                    "backed ${backed.title}",
                )
            }
            assertTrue(exists(sharedPerson.value))
        }

    @Test
    fun `reading tags runs on at most 4 files at once and an unreadable file never stops the scan`() =
        runBlocking {
            repeat(24) { i ->
                env.device.put(
                    "/m",
                    "song_$i.mp3",
                    Tags("Song $i", durationMs = 60_000L + i),
                    bytes = 1_000L + i,
                    unreadable = i == 5,
                )
            }
            env.device.onTags = { _, _ -> repeat(5) { yield() } }

            env.library.addFolder("/m", "Music")

            assertTrue(
                env.device.maxActiveTags.get() in 1..4,
                "maxActiveTags=${env.device.maxActiveTags.get()}",
            )
            val tracks = env.library.shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK)).first()
            assertEquals(24, tracks.size)
            assertTrue(tracks.any { it.title == "song_5" })
            assertEquals(
                FolderState.READY,
                env.library.folders
                    .await { it.singleOrNull()?.state == FolderState.READY }
                    .single()
                    .state,
            )
        }

    @Test
    fun `a scan of 500 known files makes at most 5 queries to look them up`() = runBlocking {
        repeat(500) { i ->
            env.device.put(
                "/bulk",
                "d${i / 25}/track_$i.mp3",
                Tags(
                    title = "Track $i",
                    artist = "Artist ${i % 20}",
                    album = "Album ${i / 25}",
                    durationMs = 100_000L + i,
                ),
                bytes = 5_000L + i,
                modifiedAtMs = 10_000L + i,
            )
        }
        env.library.addFolder("/bulk", "Bulk")
        env.library.folders.await {
            it.singleOrNull()?.files == 500 && it[0].state == FolderState.READY
        }
        env.library.marks.await { it.saved.size == 520 }

        env.device.tagCalls.set(0)
        val (_, queries) = env.database.countQueries { env.library.scan() }

        assertEquals(0, env.device.tagCalls.get())
        val fileLookups = queries.count {
            Regex("\\bfile\\b", RegexOption.IGNORE_CASE).containsMatchIn(it)
        }
        assertTrue(
            fileLookups in 1..5,
            "expected 1..5 file lookup queries, got $fileLookups: $queries",
        )
    }
}
