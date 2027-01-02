package org.vehicoule.app.demo

import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.vehicoule.api.Clock
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.api.Status
import org.vehicoule.api.Universe

/**
 * Moves time forward without a sound. It does not go on by itself at the end of a track, and does
 * not shuffle.
 */
internal class DemoPlayer : Player {
    override val state = MutableStateFlow(PlayerState())
    override val queue = MutableStateFlow(Queue())
    private var entries = 0

    override fun play(items: List<Item>, startAt: Int?, shuffled: Boolean) {
        if (items.isEmpty()) return
        queue.value = Queue(items.map(::entry), startAt ?: 0)
        show(startAt ?: 0)
    }

    override fun playAll(inside: Item, startAt: ItemId?, shuffled: Boolean) {
        val tracks = inside(inside)
        play(tracks, tracks.indexOfFirst { it.id == startAt }.coerceAtLeast(0), shuffled)
    }

    override fun playList(list: ItemId, startAt: EntryId?, shuffled: Boolean) = Unit

    override fun playRadio(item: Item) =
        play(listOf(item) + DemoItems.tracks.filter { it.id != item.id }.take(10), 0, false)

    override fun resume() = move(speed = 1f)

    override fun resume(items: List<Item>) {
        resume()
        val alone = queue.value.entries.singleOrNull()?.item ?: return
        val all = items.flatMap { if (it.kind == Kind.TRACK) listOf(it) else inside(it) }
        addLast(all.drop(all.indexOfFirst { it.id == alone.id } + 1))
    }

    override fun resume(universe: Universe) = resume()

    override fun pause() = move(speed = 0f)

    override fun next() = show(queue.value.current + 1)

    override fun previous() =
        if (state.value.clock.now() > 3_000) seek(0) else show(queue.value.current - 1)

    override fun seek(positionMs: Long) = move(positionMs, state.value.clock.speed)

    override fun stop() = state.update { PlayerState(shuffled = it.shuffled, repeat = it.repeat) }

    override fun jump(entry: EntryId) = show(queue.value.entries.indexOfFirst { it.id == entry })

    override fun addNext(items: List<Item>) = queue.update {
        it.copy(
            entries =
                it.entries.toMutableList().apply { addAll(it.current + 1, items.map(::entry)) },
        )
    }

    override fun addLast(items: List<Item>) = queue.update {
        it.copy(entries = it.entries + items.map(::entry))
    }

    override fun remove(entry: EntryId) = rearrange { entries -> entries.filter { it.id != entry } }

    override fun move(entry: EntryId, before: EntryId?) = rearrange { entries ->
        val moved = entries.first { it.id == entry }
        val others = entries - moved
        val at = others.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: others.size
        others.toMutableList().apply { add(at, moved) }
    }

    override fun shuffle(on: Boolean) = state.update { it.copy(shuffled = on) }

    override fun repeat(mode: Repeat) = state.update { it.copy(repeat = mode) }

    override fun sleep(timer: Sleep?) = state.update { it.copy(sleep = timer) }

    private fun inside(group: Item) =
        DemoItems.tracks.filter { track ->
            track.parent?.id == group.id || track.creators.any { it.person == group.id }
        }

    private fun entry(item: Item) = Entry(EntryId("entry-${entries++}"), item)

    private fun show(index: Int) {
        val entry = queue.value.entries.getOrNull(index) ?: return
        queue.update { it.copy(current = index) }
        state.update {
            it.copy(
                current = entry,
                status = Status.PLAYING,
                clock = Clock(0, TimeSource.Monotonic.markNow(), 1f),
                durationMs = entry.item.durationMs,
            )
        }
    }

    private fun move(positionMs: Long = state.value.clock.now(), speed: Float) {
        if (state.value.current == null) return
        state.update {
            it.copy(
                status = if (speed == 0f) Status.PAUSED else Status.PLAYING,
                clock = Clock(positionMs, TimeSource.Monotonic.markNow(), speed),
            )
        }
    }

    /** The current track stays the current one, unless it is the one taken away. */
    private fun rearrange(change: (List<Entry>) -> List<Entry>) {
        val before = queue.value
        val after = change(before.entries)
        val current = after.indexOfFirst { it.id == state.value.current?.id }
        queue.value = Queue(after, current)
        if (current < 0 && state.value.current != null) {
            if (before.current < after.size) show(before.current) else stop()
        }
    }
}
