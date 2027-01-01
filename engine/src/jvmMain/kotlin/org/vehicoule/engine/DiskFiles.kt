package org.vehicoule.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Files right inside [folder], which is made when needed. */
class DiskFiles
internal constructor(
    private val folder: File,
    private val address: (File) -> String,
    private val space: (() -> Long)?,
) : OwnFiles {
    constructor(
        folder: File,
        address: (File) -> String = File::getPath,
    ) : this(folder, address, null)

    override suspend fun list(): Map<String, Long> = io {
        folder.listFiles().orEmpty().filter { it.regular() }.associate { it.name to it.length() }
    }

    override suspend fun size(name: String) = io {
        file(name).takeIf { it.regular() }?.length()
    }

    override suspend fun write(name: String, from: Long): Writing {
        var opened: RandomAccessFile? = null
        try {
            io {
                folder.mkdirs()
                val path = file(name)
                require(!Files.isSymbolicLink(path.toPath()))
                val file = checkFull { RandomAccessFile(path, "rw") }
                opened = file
                require(from in 0..file.length()) { "$name has ${file.length()} bytes, not $from" }
                checkFull {
                    file.setLength(from)
                    file.seek(from)
                }
            }
        } catch (e: Throwable) {
            // Also when the caller was stopped meanwhile, which drops what [io] answers.
            opened?.close()
            throw e
        }
        val file = checkNotNull(opened)
        return object : Writing {
            override suspend fun write(bytes: ByteArray) = io {
                checkFull(bytes.size.toLong()) { file.write(bytes) }
            }

            override suspend fun sync() = io { checkFull { file.fd.sync() } }

            override fun close() = file.close()
        }
    }

    override suspend fun read(name: String): ByteArray? = io {
        file(name).takeIf { it.regular() }?.readBytes()
    }

    override suspend fun sha256(name: String): String? = io {
        file(name).takeIf { it.regular() }?.inputStream()?.use { it.sha256() }
    }

    override suspend fun rename(from: String, to: String) = io {
        checkFull {
            Files.move(file(from).toPath(), file(to).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
        // The new name must be on the disk too. Windows does not open folders and needs no such
        // thing.
        try {
            FileChannel.open(folder.toPath(), READ).use { it.force(true) }
        } catch (_: IOException) {}
    }

    override suspend fun delete(name: String) = io {
        Files.deleteIfExists(file(name).toPath())
        Unit
    }

    override suspend fun freeBytes(): Long = io {
        folder.mkdirs()
        free()
    }

    override fun location(name: String): String = address(file(name))

    private fun <T> checkFull(needed: Long = 0, block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            // Java has no error of its own for a full disk.
            if (e.isDiskFull() || free() < needed + NearlyNothing) throw DiskFull(e)
            throw e
        }

    // Android could also empty the caches of other apps to make room. We never ask for that.
    //noinspection UsableSpace
    private fun free(): Long =
        space?.invoke()
            ?: generateSequence(folder) { it.parentFile }.firstOrNull(File::exists)?.usableSpace
            ?: 0L

    private fun File.regular() = Files.isRegularFile(toPath(), NOFOLLOW_LINKS)

    private fun file(name: String): File {
        require(ownName.matches(name)) { "not a name of ours: $name" }
        return File(folder, name)
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private companion object {
        const val NearlyNothing = 1L shl 20
        val ownName = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,199}")
    }
}

internal suspend fun InputStream.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val piece = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(piece)
        if (count < 0) break
        digest.update(piece, 0, count)
    }
    return digest.digest().toHexString()
}
