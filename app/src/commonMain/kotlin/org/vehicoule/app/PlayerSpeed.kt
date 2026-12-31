package org.vehicoule.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.vehicoule.api.Engine
import org.vehicoule.api.Shelf
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

/** Tap to sound, then the next track, heard for real with the first songs on this device. */
internal suspend fun playerSpeed(engine: Engine): String {
    // Or a song could come from the network.
    check(engine.plugins.installed.value.none { it.enabled }) { "turn the plugins off first" }
    val away = engine.library.marks.value.unavailable
    val songs =
        engine.library
            .shelf(Shelf.SAVED, Universe.MUSIC, trackOnly)
            .first()
            .filter { it.id !in away }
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
        return "tap to sound ${tap.inWholeMilliseconds} ms, " +
            "next tracks ${next.map { it.inWholeMilliseconds }} ms"
    } finally {
        player.stop()
    }
}
