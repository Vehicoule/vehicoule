package org.vehicoule.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Engine
import org.vehicoule.api.Kind
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

private val underWay =
    setOf(DownloadStatus.WAITING, DownloadStatus.WAITING_FOR_WIFI, DownloadStatus.RUNNING)

/**
 * Tap to sound, then the next track, heard for real with the first songs on this device, and a
 * search in the real library. Downloads may run meanwhile, to see what they slow down.
 */
suspend fun playerSpeed(engine: Engine): String {
    engine.ready()
    val here = engine.library.marks.value.onDevice
    val songs =
        engine.library
            .shelf(Shelf.SAVED, Universe.MUSIC, setOf(Kind.TRACK))
            .first()
            .filter { it.id in here }
            .take(6)
    check(songs.size > 1) { "add a folder with two songs first" }
    val player = engine.player
    // Any other entry than before: a damaged file is passed over.
    suspend fun untilHeard(act: () -> Unit): Duration {
        val before = player.state.value.current?.id
        return measureTime {
            act()
            withTimeout(10.seconds) {
                player.state.first { it.status == Status.PLAYING && it.current?.id != before }
            }
        }
    }
    player.stop()
    delay(1.seconds)
    try {
        val tap = untilHeard { player.play(songs) }
        val next = mutableListOf<Duration>()
        while (player.queue.value.run { current < entries.lastIndex }) {
            delay(1.seconds)
            next += untilHeard { player.next() }
        }
        val keys =
            songs
                .flatMap { song -> song.title.indices.map { song.title.take(it + 1) } }
                .map { measureTime { engine.library.search(it, Universe.MUSIC, limit = 20) } }
                .sorted()
        val running = engine.downloads.states.value.values.count { it.status in underWay }
        return "tap to sound ${tap.inWholeMilliseconds} ms, " +
            "next tracks ${next.map { it.inWholeMilliseconds }} ms, " +
            "a key ${keys[keys.size / 2].inWholeMilliseconds} ms, " +
            "${keys.last().inWholeMilliseconds} at most, $running downloads left"
    } finally {
        player.stop()
    }
}
