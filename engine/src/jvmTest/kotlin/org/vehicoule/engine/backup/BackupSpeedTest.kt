package org.vehicoule.engine.backup

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.sharing.Phone

private const val Songs = 20_000

/** Rules 14 and 15, with room for a slow machine: the real figures are printed. */
class BackupSpeedTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    /** A liked and played song on each row, a third of them with the same few titles. */
    private suspend fun seed() {
        phone.run {}
        val n =
            "WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < ${Songs - 1}) "
        val title = "CASE WHEN i % 3 = 0 THEN 'song ' || (i % 100) ELSE 'song ' || i END"
        phone.sql(
            "INSERT INTO item(id, universe, kind, title, sort_title, duration_ms) $n " +
                "SELECT 'id-' || i, 'music', 'track', $title, $title, 100000 + i * 5000 FROM n",
        )
        phone.sql(
            "INSERT INTO creator $n SELECT 'id-' || i, 0, 'Singer ' || (i % 500), NULL FROM n",
        )
        phone.sql(
            "INSERT INTO code $n SELECT 'id-' || i, 'isrc', 'ZZTST' || i FROM n WHERE i % 2 = 0",
        )
        phone.sql("INSERT INTO source $n SELECT 'north', 't' || i, 'id-' || i, 'origin' FROM n")
        phone.sql("INSERT INTO mark $n SELECT 'id-' || i, 1000 + i, 2000 + i, NULL FROM n")
        phone.sql(
            "INSERT INTO play(item_id, started_at_ms, played_ms) $n SELECT 'id-' || i, 3000 + i, 60000 FROM n",
        )
    }

    private fun file(i: Int) =
        Tags(
            if (i % 3 == 0) "Song ${i % 100}" else "Song $i",
            "Singer ${i % 500}",
            durationMs = 100_000L + i * 5_000,
        )

    @Test
    fun `twenty thousand items are saved, restored and found in the files without growing slow`() =
        runBlocking {
            seed()
            lateinit var backup: ByteArray
            phone.run {
                var longest = Duration.ZERO
                val made = measureTime {
                    coroutineScope {
                        val making = async(Dispatchers.Default) { settings.backup() }
                        while (making.isActive) longest =
                            maxOf(
                                longest,
                                measureTime { library.search("song", Universe.MUSIC, limit = 5) },
                            )
                        backup = making.await()
                    }
                }
                println(
                    "$Songs items: saved in $made (${backup.size} bytes), search waited $longest",
                )
                assertTrue(made < 10.seconds, "saved in $made")
                assertEquals(Songs, assertOk(settings.readBackup(backup)).items)
            }

            other.run(timeoutMs = 120_000) {
                val restored = measureTime {
                    assertEquals(Answer.Ok(Unit), settings.restore(backup))
                }
                println("$Songs items: restored in $restored")
                assertTrue(restored < 15.seconds, "restored in $restored")
            }

            repeat(Songs) { other.folders.put("/m", "$it.mp3", file(it), bytes = 1_000L + it) }
            val (_, scanned) =
                measureTimedValue {
                    other.run(timeoutMs = 120_000) { library.addFolder("/m", "Music") }
                }
            println("$Songs items: found in as many files in $scanned")
            assertEquals(listOf("$Songs"), other.rows("SELECT count(*) FROM merged"))
            assertEquals(
                listOf("$Songs"),
                other.rows("SELECT count(*) FROM item WHERE kind = 'track'"),
            )
            assertEquals(listOf("0"), other.rows("SELECT count(*) FROM restored"))
            // Half a minute alone on a Mac; a busy machine takes twice that.
            assertTrue(scanned < 120.seconds, "scanned in $scanned")
        }

    private fun <T> assertOk(answer: Answer<T>): T = (answer as Answer.Ok<T>).value
}
