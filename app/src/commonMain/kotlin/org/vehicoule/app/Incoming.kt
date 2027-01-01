package org.vehicoule.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Something sent to the app from outside: a link or a `.vehicoule` file. */
sealed interface Incoming {
    data class Link(val url: String) : Incoming

    class File(val bytes: ByteArray) : Incoming

    data class Failed(val reason: String) : Incoming
}

/** One incoming link or file, paired with a monotonic [id] so it is acknowledged once. */
data class PendingIncoming(val id: Long, val value: Incoming)

/**
 * Holds the latest incoming link or file until the UI finishes reading it. Replacing the pending
 * slot keeps memory bounded if another app sends many intents in a row.
 */
class IncomingInbox {
    private data class Slot(val lastId: Long = 0L, val item: PendingIncoming? = null)

    private val slot = MutableStateFlow(Slot())
    val pending: Flow<PendingIncoming?> = slot.map { it.item }.distinctUntilChanged()

    fun offer(item: Incoming) {
        slot.update {
            val id = it.lastId + 1L
            Slot(id, PendingIncoming(id, item))
        }
    }

    fun acknowledge(id: Long) {
        slot.update { if (it.item?.id == id) it.copy(item = null) else it }
    }
}
