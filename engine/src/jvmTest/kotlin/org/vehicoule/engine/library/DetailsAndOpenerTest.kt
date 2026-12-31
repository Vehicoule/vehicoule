package org.vehicoule.engine.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Details
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.engine.Playable
import org.vehicoule.engine.keep
import org.vehicoule.engine.recordPlay

class DetailsAndOpenerTest {
    private val env = LibraryFixture()

    @AfterTest fun clean() = env.close()

    @Test
    fun `details of an album lists its tracks ordered by group, number and title`() = runBlocking {
        val record = album("alb", "Low Tide")
        val p = Parent("Low Tide", record.id)
        val d2t1 = track("d2t1", "Disc Two", parent = p, group = 2, number = 1)
        val d1t10 = track("d1t10", "Tenth", parent = p, group = 1, number = 10)
        val d1t2Fable = track("d1t2b", "Fable", parent = p, group = 1, number = 2)
        val d1t2Elan = track("d1t2a", "Élan", parent = p, group = 1, number = 2)
        val d1t1 = track("d1t1", "First", parent = p, group = 1, number = 1)
        val other = track("other", "Unrelated")

        env.database.use {
            keep(record)
            for (item in listOf(d2t1, d1t10, d1t2Fable, d1t2Elan, d1t1, other)) keep(item)
        }

        val details = env.library.details(record).first()
        assertEquals(record.id, details.item.id)
        assertFalse(details.loading)
        assertNull(details.problem)
        assertEquals(
            listOf(d1t1.id, d1t2Elan.id, d1t2Fable.id, d1t10.id, d2t1.id),
            details.content.items.map { it.id },
        )
    }

    @Test
    fun `details of a person returns their tracks most played first and a row of their albums`() =
        runBlocking {
            val artist = person("ana", "Ana")
            val other = person("bob", "Bob")
            val creator = listOf(Creator("Ana", artist.id))
            val alb1 = album("a1", "First Album", creators = creator)
            val alb2 = album("a2", "Second Album", creators = creator)
            val bobAlb = album("a3", "Bob Album", creators = listOf(Creator("Bob", other.id)))
            val tLow =
                track("t1", "Once", creators = creator, parent = Parent("First Album", alb1.id))
            val tTop =
                track("t2", "Top", creators = creator, parent = Parent("Second Album", alb2.id))
            val tZero =
                track("t3", "Never", creators = creator, parent = Parent("Second Album", alb2.id))
            val tBob = track("t4", "Other", creators = listOf(Creator("Bob", other.id)))

            env.database.use {
                for (item in listOf(artist, other, alb1, alb2, bobAlb, tLow, tTop, tZero, tBob)) {
                    keep(item)
                }
                recordPlay(tLow.id, 1_000L, 60_000L)
                repeat(4) { recordPlay(tTop.id, 2_000L + it * 100L, 60_000L) }
            }

            val details = env.library.details(artist).first()
            assertEquals(artist.id, details.item.id)
            assertFalse(details.loading)
            assertEquals(listOf(tTop.id, tLow.id, tZero.id), details.content.items.map { it.id })
            assertEquals(1, details.rows.size)
            assertEquals(setOf(alb1.id, alb2.id), details.rows.single().items.map { it.id }.toSet())
        }

    @Test
    fun `details of a track returns itself and an unknown item gives Details without writing a row`() =
        runBlocking {
            val stored = track("t1", "Stored", durationMs = 195_000, year = 2024)
            env.database.use { keep(stored) }

            val trackDetails = env.library.details(track("t1", "Stored", durationMs = null)).first()
            assertEquals(stored, trackDetails.item)
            assertEquals(emptyList(), trackDetails.content.items)
            assertEquals(emptyList(), trackDetails.rows)
            assertFalse(trackDetails.loading)

            val ghost = track("ghost", "Not Stored")
            val ghostDetails = env.library.details(ghost).first()
            assertEquals(Details(ghost), ghostDetails)
            assertFalse(env.database.use { itemQueries.exists(ghost.id.value).executeAsOne() })
        }

    @Test
    fun `details follows live changes to items and plays`() = runBlocking {
        val artist = person("ana", "Ana")
        val record = album("alb", "Album", creators = listOf(Creator("Ana", artist.id)))
        val t1 =
            track(
                "t1",
                "One",
                creators = listOf(Creator("Ana", artist.id)),
                parent = Parent("Album", record.id),
                number = 1,
            )
        val t2 =
            track(
                "t2",
                "Two",
                creators = listOf(Creator("Ana", artist.id)),
                parent = Parent("Album", record.id),
                number = 2,
            )
        env.database.use {
            keep(artist)
            keep(record)
            keep(t1)
        }

        val albumReady = CompletableDeferred<Unit>()
        val albumSeen = async {
            env.library.details(record).onEach { albumReady.complete(Unit) }.take(2).toList()
        }
        withTimeout(5_000) {
            albumReady.await()
            env.library.save(listOf(t2), true)
            val updates = albumSeen.await()
            assertEquals(listOf(t1.id), updates[0].content.items.map { it.id })
            assertEquals(listOf(t1.id, t2.id), updates[1].content.items.map { it.id })
        }

        // Person details updates when play counts change.
        env.database.use { recordPlay(t1.id, 1_000L, 60_000L) }
        val personReady = CompletableDeferred<Unit>()
        val personSeen = async {
            env.library.details(artist).onEach { personReady.complete(Unit) }.take(2).toList()
        }
        withTimeout(5_000) {
            personReady.await()
            env.database.use {
                recordPlay(t2.id, 2_000L, 60_000L)
                recordPlay(t2.id, 3_000L, 60_000L)
            }
            val updates = personSeen.await()
            assertEquals(listOf(t1.id, t2.id), updates[0].content.items.map { it.id })
            assertEquals(listOf(t2.id, t1.id), updates[1].content.items.map { it.id })
        }
    }

    @Test
    fun `FileOpener gives Media of the first present file and NOT_FOUND when nothing is present`() =
        runBlocking {
            val present = track("p", "Present")
            val missing = track("m", "Missing")
            val lost = track("l", "Lost")
            val failed = track("f", "Failed")
            val mixed = track("x", "Mixed")
            val bare = track("b", "Bare")
            env.database.use {
                for (item in listOf(present, missing, lost, failed, mixed, bare)) keep(item)
            }
            env.setFolderAndFile(
                "/ok",
                "/ok/present.mp3",
                present.id,
                problem = null,
                missing = false,
            )
            env.setFolderAndFile(
                "/ok",
                "/ok/missing.mp3",
                missing.id,
                problem = null,
                missing = true,
            )
            env.setFolderAndFile(
                "/lost",
                "/lost/song.mp3",
                lost.id,
                problem = "access_lost",
                missing = false,
            )
            env.setFolderAndFile(
                "/fail",
                "/fail/song.mp3",
                failed.id,
                problem = "failed",
                missing = false,
            )
            env.setFolderAndFile(
                "/lost",
                "/lost/mixed.mp3",
                mixed.id,
                problem = "access_lost",
                missing = false,
            )
            env.setFolderAndFile(
                "/ok",
                "/ok/mixed-missing.mp3",
                mixed.id,
                problem = null,
                missing = true,
            )
            env.setFolderAndFile(
                "/ok",
                "/ok/mixed-good.mp3",
                mixed.id,
                problem = null,
                missing = false,
            )

            val opener = FileOpener(env.database)

            for (fresh in listOf(false, true)) {
                val ok = assertIs<Answer.Ok<Playable>>(opener.open(present, fresh))
                assertEquals("/ok/present.mp3", ok.value.media.location)
                assertNull(ok.value.media.http)
                assertNull(ok.value.expiresAtMs)
            }

            val mixedOk = assertIs<Answer.Ok<Playable>>(opener.open(mixed, false))
            assertEquals("/ok/mixed-good.mp3", mixedOk.value.media.location)

            for (unavailable in listOf(missing, lost, failed, bare, track("unknown"))) {
                assertEquals(Answer.Failed(Problem.NOT_FOUND), opener.open(unavailable, false))
            }
        }

    @Test
    fun `opening a local file does not wait for a long write`() =
        runBlocking<Unit> {
            val song = track("song")
            env.database.use { keep(song) }
            env.setFolderAndFile("/ok", "/ok/song.mp3", song.id)
            val started = CountDownLatch(1)
            val end = CountDownLatch(1)
            val writing =
                launch(Dispatchers.IO) {
                    env.database.use {
                        started.countDown()
                        end.await(5, TimeUnit.SECONDS)
                    }
                }
            started.await()
            val answer =
                try {
                    withTimeoutOrNull(2_000) { FileOpener(env.database).open(song, false) }
                } finally {
                    end.countDown()
                }
            writing.join()
            assertIs<Answer.Ok<Playable>>(answer)
        }
}
