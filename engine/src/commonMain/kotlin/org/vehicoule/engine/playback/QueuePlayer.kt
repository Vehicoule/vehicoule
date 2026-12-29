package org.vehicoule.engine.playback

import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.vehicoule.api.Answer
import org.vehicoule.api.EntryId
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Next
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Queue
import org.vehicoule.api.Repeat
import org.vehicoule.api.Sleep
import org.vehicoule.engine.Database
import org.vehicoule.engine.Opener
import org.vehicoule.engine.Sound

/** What goes well after an item, from a plugin. */
internal fun interface Radio {
    suspend fun after(item: ItemId, next: Next?): Answer<ItemList>
}

/**
 * The queue and its rules, above whatever makes the sound. All the work happens in [scope], one
 * command at a time. [now] is in milliseconds since 1970.
 */
internal class QueuePlayer(
    private val database: Database,
    private val opener: Opener,
    private val radio: Radio,
    private val sound: Sound,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val random: Random = Random,
) : Player {
    override val state: StateFlow<PlayerState>
        get() = TODO()

    override val queue: StateFlow<Queue>
        get() = TODO()

    /** Returns once the queue of the last time is back, or once it is known that there is none. */
    suspend fun restored(): Unit = TODO()

    /** Writes what is not written yet. Called when the app may be killed. */
    suspend fun flush(): Unit = TODO()

    override fun play(items: List<Item>, startAt: Int, shuffled: Boolean): Unit = TODO()

    override fun playList(list: ItemId, startAt: EntryId?, shuffled: Boolean): Unit = TODO()

    override fun playRadio(item: Item): Unit = TODO()

    override fun resume(): Unit = TODO()

    override fun pause(): Unit = TODO()

    override fun next(): Unit = TODO()

    override fun previous(): Unit = TODO()

    override fun seek(positionMs: Long): Unit = TODO()

    override fun stop(): Unit = TODO()

    override fun jump(entry: EntryId): Unit = TODO()

    override fun addNext(items: List<Item>): Unit = TODO()

    override fun addLast(items: List<Item>): Unit = TODO()

    override fun remove(entry: EntryId): Unit = TODO()

    override fun move(entry: EntryId, before: EntryId?): Unit = TODO()

    override fun shuffle(on: Boolean): Unit = TODO()

    override fun repeat(mode: Repeat): Unit = TODO()

    override fun sleep(timer: Sleep?): Unit = TODO()
}
