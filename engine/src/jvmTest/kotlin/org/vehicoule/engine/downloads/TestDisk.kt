package org.vehicoule.engine.downloads

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.OwnFiles
import org.vehicoule.engine.Writing

internal enum class Step {
    OPEN,
    WRITE,
    WRITTEN,
    SYNCED,
    LISTED,
    HASHING,
    HASHED,
    RENAMING,
    RENAMED,
    DELETE,
}

internal class TestDisk(val disk: DiskFiles) : OwnFiles by disk {
    val steps = CopyOnWriteArrayList<Step>()
    var free = 4_000_000_000L
    var powered = true
    var intercept: suspend (Step) -> Unit = {}

    fun stopAt(step: Step, occurrence: Int = 1): Gate {
        val gate = Gate()
        var left = occurrence
        intercept = { if (it == step && --left == 0) gate.stop() }
        return gate
    }

    private suspend fun call(step: Step) {
        if (!powered) throw CancellationException("Power lost")
        steps += step
        intercept(step)
        if (!powered) throw CancellationException("Power lost")
    }

    var freeReads = 0

    override suspend fun freeBytes() = free.also { freeReads++ }

    override suspend fun list() = disk.list().also { call(Step.LISTED) }

    override suspend fun write(name: String, from: Long): Writing {
        call(Step.OPEN)
        val out = disk.write(name, from)
        return object : Writing by out {
            override suspend fun write(bytes: ByteArray) {
                call(Step.WRITE)
                out.write(bytes)
                call(Step.WRITTEN)
            }

            override suspend fun sync() {
                out.sync()
                call(Step.SYNCED)
            }
        }
    }

    override suspend fun sha256(name: String): String? {
        call(Step.HASHING)
        return disk.sha256(name).also { call(Step.HASHED) }
    }

    override suspend fun rename(from: String, to: String) {
        call(Step.RENAMING)
        disk.rename(from, to)
        call(Step.RENAMED)
    }

    override suspend fun delete(name: String) {
        call(Step.DELETE)
        disk.delete(name)
    }
}
