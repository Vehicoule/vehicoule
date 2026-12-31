package org.vehicoule.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.db.Play

class PlaysTest {
    private val folder: File = Files.createTempDirectory("vehicoule").toFile()
    private val database = Database(File(folder, "library.db").path)
    private val item = ItemId("1")

    @AfterTest
    fun clean() {
        runBlocking { database.close() }
        folder.deleteRecursively()
    }

    @Test
    fun `the same play is written once and keeps its last time`() = runBlocking {
        val plays = database.use {
            itemQueries.put(item.value, "music", "track", "Song", "song")
            recordPlay(item, 1_000, 30_000)
            recordPlay(item, 1_000, 90_000)
            playQueries.plays().executeAsList()
        }
        assertEquals(listOf(Play(1, "1", 1_000, 90_000)), plays)
    }

    @Test
    fun `a play that ends after the history was cleared stays out`() = runBlocking {
        val plays = database.use {
            itemQueries.put(item.value, "music", "track", "Song", "song")
            recordPlay(item, 1_000, 30_000)
            val before = historyGeneration(Universe.MUSIC)
            clearPlays(Universe.MUSIC)
            recordPlay(item, 1_000, 90_000, Universe.MUSIC, before)
            recordPlay(item, 60_000, 30_000)
            playQueries.plays().executeAsList().map { it.started_at_ms }
        }
        assertEquals(listOf(60_000L), plays)
    }

    @Test
    fun `clearing one history does not touch what is heard in another`() = runBlocking {
        val plays = database.use {
            itemQueries.put(item.value, "music", "track", "Song", "song")
            // What an older version of the app wrote.
            settingQueries.setSetting("history_cleared_at", "7")
            val before = historyGeneration(Universe.MUSIC)
            clearPlays(Universe.VIDEO)
            recordPlay(item, 1_000, 90_000, Universe.MUSIC, before)
            playQueries.plays().executeAsList().map { it.started_at_ms }
        }
        assertEquals(listOf(1_000L), plays)
    }
}
