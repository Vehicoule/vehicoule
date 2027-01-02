package org.vehicoule.android

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM
import android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST
import android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST
import android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER
import android.media.MediaMetadataRetriever.METADATA_KEY_DATE
import android.media.MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER
import android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
import android.media.MediaMetadataRetriever.METADATA_KEY_TITLE
import android.media.MediaMetadataRetriever.METADATA_KEY_YEAR
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.vehicoule.api.Cover
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Listing
import org.vehicoule.engine.Tags

internal const val STORAGE = "com.android.externalstorage.documents"

/** Written `volume:path`, with an empty path for the whole volume. */
internal fun storageContains(outer: String, inner: String): Boolean =
    inner == outer || inner.startsWith(if (outer.endsWith(":")) outer else "$outer/")

/**
 * Picked folders read through SAF, tags via [MediaMetadataRetriever], covers via [ImageDecoder].
 */
class SystemFolders(context: Context, private val covers: File) : Folders {
    private val resolver = context.contentResolver
    // Remembered while listing so cover() avoids re-querying the folder for every track.
    private val siblingCovers = ConcurrentHashMap<String, List<String>>()

    override fun contains(outer: String, inner: String): Boolean {
        if (outer == inner) return true
        val (outerTree, innerTree) = outer.toUri() to inner.toUri()
        // Only the system's own storage writes paths in its document numbers.
        if (outerTree.authority != STORAGE || innerTree.authority != STORAGE) return false
        return try {
            storageContains(
                DocumentsContract.getTreeDocumentId(outerTree),
                DocumentsContract.getTreeDocumentId(innerTree),
            )
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override suspend fun list(folder: String): Listing =
        withContext(Dispatchers.IO) {
            val tree = folder.toUri()
            val root =
                try {
                    DocumentsContract.getTreeDocumentId(tree)
                } catch (e: IllegalArgumentException) {
                    throw FolderLost(e)
                }
            val files = mutableListOf<FoundFile>()
            var complete = true
            val seen = hashSetOf(root)
            val todo = ArrayDeque<String>().apply { add(root) }
            while (todo.isNotEmpty()) {
                ensureActive()
                val at = todo.removeFirst()
                val (inside, whole) =
                    try {
                        children(tree, at).also {
                            // A folder that is gone looks empty to some providers.
                            if (at == root && it.first.isEmpty()) checkExists(tree, root)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Providers throw almost anything when a card is removed or access revoked.
                        if (at == root) throw FolderLost(e)
                        complete = false
                        continue
                    }
                if (!whole) complete = false
                val parentUri = documentAddress(tree, at)
                val directory = albumDirectory(parentUri)
                siblingCovers[parentUri] =
                    coverCandidates(inside).map { documentAddress(tree, it.id) }
                for (child in inside) {
                    if (child.name.startsWith(".")) continue
                    if (child.isFolder) {
                        // Some providers contain themselves.
                        if (seen.add(child.id)) todo.addLast(child.id)
                    } else if (isAudioFile(child.name)) {
                        files +=
                            FoundFile(
                                location = documentAddress(tree, child.id),
                                name = child.name,
                                parent = directory,
                                bytes = child.size,
                                modifiedAtMs = child.modifiedAtMs,
                            )
                    }
                }
            }
            Listing(files, complete)
        }

    override suspend fun tags(file: FoundFile): Tags =
        withContext(Dispatchers.IO) {
            ensureActive()
            openDescriptor(file.location).use { descriptor ->
                val retriever = MediaMetadataRetriever()
                try {
                    // The descriptor stays open until the last field is extracted.
                    retriever.setDataSource(descriptor.fileDescriptor)
                    extractTags(retriever)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Tags()
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {}
                }
            }
        }

    override suspend fun cover(file: FoundFile): Cover? =
        withContext(Dispatchers.IO) {
            ensureActive()
            readEmbeddedPicture(file.location)?.let(::keepCover)?.let {
                return@withContext it
            }
            for (siblingUri in findSiblingCovers(file)) {
                ensureActive()
                val bytes = readBoundedBytes(siblingUri) ?: continue
                keepCover(bytes)?.let {
                    return@withContext it
                }
            }
            null
        }

    private class Child(
        val id: String,
        val name: String,
        val isFolder: Boolean,
        val size: Long,
        val modifiedAtMs: Long,
    )

    private fun checkExists(tree: Uri, folderId: String) {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, folderId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID)
        val found = resolver.query(uri, columns, null, null, null)?.use { it.count > 0 }
        if (found != true) throw IOException("no such folder")
    }

    /** What is inside, and whether that is all of it. */
    private suspend fun children(tree: Uri, folderId: String): Pair<List<Child>, Boolean> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
        val columns =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
            )
        val rows = resolver.query(uri, columns, null, null, null) ?: throw IOException("no answer")
        return rows.use { cursor ->
            var read = 0
            val inside = buildList {
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    read++
                    add(
                        Child(
                            id = cursor.getString(0) ?: continue,
                            name = cursor.getString(1) ?: continue,
                            isFolder = cursor.getString(2) == Document.MIME_TYPE_DIR,
                            size = cursor.long(3),
                            modifiedAtMs = cursor.long(4),
                        ),
                    )
                }
            }
            // A provider that dies ends the list without an error.
            if (read < cursor.count) throw IOException("read $read of ${cursor.count}")
            val extras = cursor.extras
            val unfinished =
                extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                    extras.getString(DocumentsContract.EXTRA_ERROR) != null
            inside to (!unfinished && inside.size == read)
        }
    }

    private fun openDescriptor(location: String): ParcelFileDescriptor =
        try {
            resolver.openFileDescriptor(location.toUri(), "r") ?: throw IOException("no descriptor")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val tree = location.toUri()
            try {
                checkExists(tree, DocumentsContract.getTreeDocumentId(tree))
            } catch (lost: CancellationException) {
                throw lost
            } catch (lost: Exception) {
                throw FolderLost(lost)
            }
            throw IOException("cannot open $location", e)
        }

    private fun extractTags(retriever: MediaMetadataRetriever): Tags =
        Tags(
            title = retriever.text(METADATA_KEY_TITLE),
            artist = retriever.text(METADATA_KEY_ARTIST),
            album = retriever.text(METADATA_KEY_ALBUM),
            albumArtist = retriever.text(METADATA_KEY_ALBUMARTIST),
            number = retriever.positiveInt(METADATA_KEY_CD_TRACK_NUMBER),
            disc = retriever.positiveInt(METADATA_KEY_DISC_NUMBER),
            year =
                retriever.positiveInt(METADATA_KEY_YEAR)
                    ?: retriever.text(METADATA_KEY_DATE)?.let(::yearOf),
            isrc = null,
            durationMs = retriever.text(METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L },
        )

    private fun readEmbeddedPicture(location: String): ByteArray? =
        try {
            openDescriptor(location).use { descriptor ->
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(descriptor.fileDescriptor)
                    retriever.embeddedPicture
                } finally {
                    try {
                        retriever.release()
                    } catch (_: Exception) {}
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FolderLost) {
            throw e
        } catch (_: Exception) {
            null
        }

    private suspend fun findSiblingCovers(file: FoundFile): List<String> {
        return try {
            val tree = file.location.toUri()
            val parentId = DocumentsContract.getDocumentId(file.parent.toUri())
            val parentUri = documentAddress(tree, parentId)
            siblingCovers[parentUri]?.let {
                return it
            }
            val found =
                coverCandidates(children(tree, parentId).first).map { documentAddress(tree, it.id) }
            siblingCovers[parentUri] = found
            found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readBoundedBytes(uri: String): ByteArray? =
        try {
            resolver.openInputStream(uri.toUri())?.use { input ->
                // One byte over the limit so keepCover knows it is too large without reading more.
                input.readAtMost(MAX_COVER_BYTES + 1)
            }
        } catch (_: Exception) {
            null
        }

    private fun keepCover(picture: ByteArray): Cover? {
        if (picture.isEmpty() || picture.size > MAX_COVER_BYTES) return null
        val hash = sha256Hex(picture)
        val largeFile = File(covers, "$hash-l.jpg")
        val smallFile = File(covers, "$hash-s.jpg")
        val result = Cover("cover:$hash-l", "cover:$hash-s")
        // Small is written last: once it exists alongside large, both are complete.
        if (smallFile.isFile && largeFile.isFile) return result
        return try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(picture))
            covers.mkdirs()
            writeScaledJpeg(source, LARGE_SHORT_SIDE, largeFile)
            writeScaledJpeg(source, SMALL_SHORT_SIDE, smallFile)
            result
        } catch (_: Exception) {
            null
        }
    }

    private fun writeScaledJpeg(source: ImageDecoder.Source, maxShortSide: Int, target: File) {
        val bitmap = decodeScaled(source, maxShortSide)
        val part = File.createTempFile(".part-", ".tmp", covers)
        try {
            part.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    throw IOException("cannot encode $target")
                }
            }
            moveIntoPlace(part, target)
        } finally {
            part.delete()
            bitmap.recycle()
        }
    }

    private fun decodeScaled(source: ImageDecoder.Source, maxShortSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            if (!dimensionsAllowed(w, h)) throw IOException("refused: $w x $h")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (tw, th) = targetSize(w, h, maxShortSide)
            if (tw != w || th != h) decoder.setTargetSize(tw, th)
        }

    private fun Cursor.long(column: Int): Long = if (isNull(column)) 0L else getLong(column)

    private fun MediaMetadataRetriever.text(key: Int): String? = runCatching {
        extractMetadata(key)
    }
        .getOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    private fun MediaMetadataRetriever.positiveInt(key: Int): Int? =
        text(key)?.takeWhile { it.isDigit() }?.toIntOrNull()?.takeIf { it > 0 }

    private fun coverCandidates(children: List<Child>): List<Child> =
        children
            .asSequence()
            .filter { !it.isFolder && !it.name.startsWith(".") }
            .mapNotNull { child -> coverRank(child.name)?.let { rank -> rank to child } }
            .sortedWith(compareBy<Pair<Int, Child>> { it.first }.thenBy { it.second.name })
            .map { it.second }
            .toList()
}

/** An M4A without a year gives the day its file was made instead: "20230415T101112.000Z". */
internal fun yearOf(date: String): Int? =
    date
        .takeUnless { Regex("\\d{8}T.*").matches(it) }
        ?.takeWhile { it.isDigit() }
        ?.take(4)
        ?.toIntOrNull()
        ?.takeIf { it > 0 }

private const val MAX_COVER_BYTES = 16 shl 20
private const val MAX_PIXELS = 64_000_000L
private const val MAX_ASPECT_RATIO = 16L
private const val LARGE_SHORT_SIDE = 1_080
private const val SMALL_SHORT_SIDE = 256
private const val JPEG_QUALITY = 88

private val AudioExtensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav")
private val CoverExtensions = setOf("jpg", "jpeg", "png", "webp")
private val CoverNames = listOf("cover", "folder", "front")
private const val HexDigits = "0123456789abcdef"

internal fun albumDirectory(parentUri: String): String =
    parentUri.substringBeforeLast("/tree/") +
        "/document/" +
        parentUri.substringAfterLast("/document/")

private fun documentAddress(tree: Uri, id: String): String =
    DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()

private fun isAudioFile(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return false
    return name.substring(dot + 1).lowercase(Locale.ROOT) in AudioExtensions
}

private fun coverRank(name: String): Int? {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return null
    val ext = name.substring(dot + 1).lowercase(Locale.ROOT)
    if (ext !in CoverExtensions) return null
    val base = name.substring(0, dot).lowercase(Locale.ROOT)
    val index = CoverNames.indexOf(base)
    return if (index >= 0) index else null
}

private fun dimensionsAllowed(w: Int, h: Int): Boolean {
    if (w <= 0 || h <= 0) return false
    if (w.toLong() * h.toLong() > MAX_PIXELS) return false
    return max(w, h).toLong() <= min(w, h).toLong() * MAX_ASPECT_RATIO
}

private fun targetSize(w: Int, h: Int, maxShortSide: Int): Pair<Int, Int> {
    val shortSide = min(w, h)
    if (shortSide <= maxShortSide) return w to h
    return if (w <= h) {
        maxShortSide to
            ((h.toLong() * maxShortSide + shortSide / 2) / shortSide).toInt().coerceAtLeast(1)
    } else {
        ((w.toLong() * maxShortSide + shortSide / 2) / shortSide).toInt().coerceAtLeast(1) to
            maxShortSide
    }
}

private fun moveIntoPlace(part: File, target: File) {
    val src = part.toPath()
    val dst = target.toPath()
    try {
        Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val read = read(buffer, 0, min(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val chars = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val b = digest[i].toInt() and 0xFF
        chars[i * 2] = HexDigits[b ushr 4]
        chars[i * 2 + 1] = HexDigits[b and 0x0F]
    }
    return String(chars)
}
