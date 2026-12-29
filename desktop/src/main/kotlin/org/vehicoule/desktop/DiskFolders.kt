package org.vehicoule.desktop

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.gagravarr.ogg.OggFile
import org.gagravarr.opus.OpusFile
import org.gagravarr.opus.OpusStatistics
import org.gagravarr.vorbis.VorbisStyleComments
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.vehicoule.api.Cover
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.Folders
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Listing
import org.vehicoule.engine.Tags

/**
 * Desktop folders walked with `java.nio.file`, tags via jaudiotagger/vorbis-java, covers via Skia.
 */
class DiskFolders(private val covers: File) : Folders {
    /**
     * By folder, from the last [list]: looking again for each song takes forever in a large one.
     */
    private val siblingCovers = ConcurrentHashMap<String, List<Path>>()

    init {
        for (logger in QuietJaudiotaggerLoggers) logger.level = Level.OFF
    }

    override suspend fun list(folder: String): Listing =
        withContext(Dispatchers.IO) {
            val root = runCatching {
                Path.of(folder).toAbsolutePath().normalize()
            }
                .getOrElse { throw FolderLost(it) }
            if (!Files.isDirectory(root)) throw FolderLost()
            val rootReal = runCatching { root.toRealPath() }.getOrElse { throw FolderLost(it) }
            val files = mutableListOf<FoundFile>()
            var complete = true
            val seenDirs = hashSetOf(rootReal)
            val seenFiles = hashSetOf<Path>()
            val todo = ArrayDeque<Path>().apply { add(root) }
            while (todo.isNotEmpty()) {
                ensureActive()
                val dir = todo.removeFirst()
                val entries =
                    try {
                        Files.newDirectoryStream(dir).use { stream ->
                            buildList {
                                for (entry in stream) {
                                    ensureActive()
                                    add(entry)
                                }
                            }
                                .sortedBy { it.fileName?.toString().orEmpty() }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (dir == root) throw FolderLost(e)
                        complete = false
                        continue
                    }
                siblingCovers[dir.toString()] = coverCandidates(entries)
                for (entry in entries) {
                    ensureActive()
                    val name = entry.fileName?.toString() ?: continue
                    if (name.startsWith(".")) continue
                    val attrs =
                        try {
                            Files.readAttributes(entry, BasicFileAttributes::class.java)
                        } catch (_: Exception) {
                            complete = false
                            continue
                        }
                    if (attrs.isDirectory) {
                        val real = runCatching { entry.toRealPath() }.getOrNull()
                        if (real == null) complete = false
                        else if (seenDirs.add(real)) todo.addLast(entry)
                    } else if (attrs.isRegularFile && extensionOf(name) in AudioExtensions) {
                        val real = runCatching { entry.toRealPath() }.getOrNull()
                        if (real == null) {
                            complete = false
                        } else if (seenFiles.add(real)) {
                            val abs = entry.toAbsolutePath().normalize()
                            files +=
                                FoundFile(
                                    location = abs.toString(),
                                    name = name,
                                    parent = dir.toString(),
                                    bytes = attrs.size(),
                                    modifiedAtMs = attrs.lastModifiedTime().toMillis(),
                                )
                        }
                    }
                }
            }
            Listing(files, complete)
        }

    override suspend fun tags(file: FoundFile): Tags =
        withContext(Dispatchers.IO) {
            ensureActive()
            val path =
                try {
                    Path.of(file.location)
                } catch (e: InvalidPathException) {
                    throw IOException("invalid path: ${file.location}", e)
                }
            ensureOpenable(path)
            val ioFile = path.toFile()
            val ext = extensionOf(path.fileName?.toString().orEmpty())
            try {
                if (ext == "opus") {
                    readOpusTags(ioFile)
                } else {
                    try {
                        readJaudiotaggerTags(ioFile)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Ogg containers with .ogg/.oga extension can carry Opus streams.
                        if (ext == "ogg" || ext == "oga") readOpusTags(ioFile) else throw e
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Re-check so a mid-read removal or permission loss still reports IOException.
                ensureOpenable(path)
                Tags()
            } catch (_: OutOfMemoryError) {
                // A damaged file announced a picture of 2 GB, and the library believed it.
                Tags()
            }
        }

    override suspend fun cover(file: FoundFile): Cover? =
        withContext(Dispatchers.IO) {
            ensureActive()
            val path = runCatching { Path.of(file.location) }.getOrNull() ?: return@withContext null
            readEmbeddedPicture(path)?.let(::keepCover)?.let {
                return@withContext it
            }
            val parentDir =
                runCatching { if (file.parent.isNotEmpty()) Path.of(file.parent) else path.parent }
                    .getOrElse { path.parent } ?: return@withContext null
            val candidates =
                siblingCovers.computeIfAbsent(parentDir.toString()) {
                    runCatching { Files.newDirectoryStream(parentDir).use { coverCandidates(it) } }
                        .getOrDefault(emptyList())
                }
            for (candidate in candidates) {
                ensureActive()
                val bytes = readBoundedBytes(candidate) ?: continue
                keepCover(bytes)?.let {
                    return@withContext it
                }
            }
            null
        }

    private fun readJaudiotaggerTags(file: File): Tags {
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tag
        val header = audioFile.audioHeader
        val durationMs = runCatching {
            val precise = header.preciseTrackLength
            if (precise > 0.0) (precise * 1000.0).toLong() else header.trackLength * 1000L
        }
            .getOrNull()
            ?.takeIf { it > 0L }
        return Tags(
            title = tag.firstText(FieldKey.TITLE),
            artist = tag.joinedText(FieldKey.ARTIST),
            album = tag.firstText(FieldKey.ALBUM),
            albumArtist = tag.joinedText(FieldKey.ALBUM_ARTIST),
            number = parsePositiveInt(tag.firstText(FieldKey.TRACK)),
            disc = parsePositiveInt(tag.firstText(FieldKey.DISC_NO)),
            year = parsePositiveInt(tag.firstText(FieldKey.YEAR)),
            isrc = parseIsrc(tag.firstText(FieldKey.ISRC)),
            durationMs = durationMs,
        )
    }

    /** The library leaves the file open when it cannot read it. */
    private fun <T> openOpus(file: File, block: (OpusFile) -> T): T =
        file.inputStream().use { block(OpusFile(OggFile(it))) }

    private fun readOpusTags(file: File): Tags =
        openOpus(file) { opus ->
            val tags = opus.tags
            Tags(
                title = tags?.title?.clean(),
                artist = tags.joinedComments("artist"),
                album = tags?.album?.clean(),
                albumArtist =
                    tags.joinedComments("albumartist") ?: tags.joinedComments("album_artist"),
                number = parsePositiveInt(tags?.trackNumber),
                disc = parsePositiveInt(tags?.getComments("discnumber")?.firstOrNull()),
                year =
                    parsePositiveInt(tags?.date)
                        ?: parsePositiveInt(tags?.getComments("year")?.firstOrNull()),
                isrc = parseIsrc(tags?.getComments("isrc")?.firstOrNull()),
                durationMs = readOpusDurationMs(file, opus)?.takeIf { it > 0L },
            )
        }

    private fun readOpusDurationMs(file: File, opus: OpusFile): Long? {
        val fromTail =
            readLastOggGranulePosition(file, opus.sid)?.let { granule ->
                ((granule - opus.info.preSkip.toLong()).coerceAtLeast(0L) * 1000L) /
                    OPUS_SAMPLE_RATE_HZ
            }
        if (fromTail != null && fromTail > 0L) return fromTail
        return runCatching { OpusStatistics(opus).apply { calculate() }.durationSeconds * 1000.0 }
            .getOrNull()
            ?.toLong()
    }

    private fun readEmbeddedPicture(path: Path): ByteArray? {
        if (!Files.isRegularFile(path)) return null
        val ioFile = path.toFile()
        val ext = extensionOf(path.fileName?.toString().orEmpty())
        return runCatching {
            if (ext == "opus") return@runCatching readOpusPicture(ioFile)
            runCatching {
                AudioFileIO.read(ioFile)
                    .tag
                    ?.artworkList
                    ?.firstOrNull { !it.isLinked && it.binaryData?.isNotEmpty() == true }
                    ?.binaryData
            }
                .getOrElse { if (ext == "ogg" || ext == "oga") readOpusPicture(ioFile) else null }
        }
            .getOrNull()
    }

    private fun readOpusPicture(file: File): ByteArray? =
        openOpus(file) { opus ->
            opus.tags
                ?.getComments("metadata_block_picture")
                .orEmpty()
                .firstNotNullOfOrNull(::decodeFlacPictureBlockBase64)
        }

    private fun coverCandidates(entries: Iterable<Path>): List<Path> =
        entries
            .mapNotNull { entry -> coverRank(entry.fileName.toString())?.let { it to entry } }
            .filter { (_, entry) -> Files.isRegularFile(entry) }
            .sortedWith(compareBy({ it.first }, { it.second.fileName.toString() }))
            .map { it.second }

    private fun readBoundedBytes(path: Path): ByteArray? = runCatching {
        if (Files.size(path) > MAX_COVER_BYTES) return null
        Files.newInputStream(path).use { it.readNBytes(MAX_COVER_BYTES + 1) }
    }
        .getOrNull()

    private fun keepCover(picture: ByteArray): Cover? {
        if (picture.isEmpty() || picture.size > MAX_COVER_BYTES) return null
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(picture))
        val largeFile = File(covers, "$hash-l.jpg")
        val smallFile = File(covers, "$hash-s.jpg")
        val result = Cover("cover:$hash-l", "cover:$hash-s")
        // Small is written last: once it exists alongside large, both are complete.
        if (smallFile.isFile && largeFile.isFile) return result
        return runCatching {
            Data.makeFromBytes(picture).use { data ->
                Codec.makeFromData(data).use { codec ->
                    val w = codec.width
                    val h = codec.height
                    if (!dimensionsAllowed(w, h)) return null
                    codec.readPixels().use { bitmap ->
                        bitmap.setImmutable()
                        Image.makeFromBitmap(bitmap).use { image ->
                            covers.mkdirs()
                            writeScaledJpeg(image, w, h, LARGE_SHORT_SIDE, largeFile)
                            writeScaledJpeg(image, w, h, SMALL_SHORT_SIDE, smallFile)
                        }
                    }
                }
            }
            result
        }
            .getOrNull()
    }

    private fun writeScaledJpeg(image: Image, w: Int, h: Int, maxShortSide: Int, target: File) {
        val (tw, th) = targetSize(w, h, maxShortSide)
        val encoded =
            Surface.makeRasterN32Premul(tw, th).use { surface ->
                surface.canvas.clear(OPAQUE_BLACK)
                surface.canvas.drawImageRect(
                    image = image,
                    src = Rect.makeWH(w.toFloat(), h.toFloat()),
                    dst = Rect.makeWH(tw.toFloat(), th.toFloat()),
                    samplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
                    paint = null,
                    strict = true,
                )
                surface.makeImageSnapshot().use { snap ->
                    snap.encodeToData(EncodedImageFormat.JPEG, JPEG_QUALITY)?.use { it.bytes }
                }
            } ?: throw IOException("cannot encode $target")
        val part = Files.createTempFile(covers.toPath(), ".part-", ".tmp")
        try {
            Files.write(part, encoded)
            try {
                Files.move(
                    part,
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(part)
        }
    }

    private fun ensureOpenable(path: Path) {
        if (!Files.isRegularFile(path)) throw IOException("file not found: $path")
        try {
            Files.newInputStream(path).use { it.read() }
        } catch (e: SecurityException) {
            throw IOException("cannot open $path", e)
        }
    }
}

private const val MAX_COVER_BYTES = 16 shl 20
private const val MAX_PIXELS = 64_000_000L
private const val MAX_ASPECT_RATIO = 16L
private const val LARGE_SHORT_SIDE = 1_080
private const val SMALL_SHORT_SIDE = 256
private const val JPEG_QUALITY = 88
private const val OPAQUE_BLACK = 0xFF000000.toInt()
private const val OPUS_SAMPLE_RATE_HZ = 48_000L
private const val OGG_TAIL_WINDOW_BYTES = 65_536L
private const val MAX_FLAC_HEADER_FIELD = 65_536
private const val MAX_FLAC_PICTURE_BASE64_CHARS = ((MAX_COVER_BYTES + 65_536) / 3) * 4 + 1_048_576

private val AudioExtensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav")
private val CoverExtensions = setOf("jpg", "jpeg", "png", "webp")
private val CoverNames = listOf("cover", "folder", "front")

// Strong references prevent LogManager from collecting and resetting jaudiotagger's loggers.
private val QuietJaudiotaggerLoggers =
    listOf("org.jaudiotagger", "org.jaudiotabgger").map { name ->
        Logger.getLogger(name).apply {
            level = Level.OFF
            useParentHandlers = false
        }
    }

private fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot <= 0 || dot == name.lastIndex) ""
    else name.substring(dot + 1).lowercase(Locale.ROOT)
}

private fun coverRank(name: String): Int? {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return null
    if (name.substring(dot + 1).lowercase(Locale.ROOT) !in CoverExtensions) return null
    return CoverNames.indexOf(name.substring(0, dot).lowercase(Locale.ROOT)).takeIf { it >= 0 }
}

private fun String.clean(): String? = trim().takeIf { it.isNotEmpty() }

private fun Tag?.firstText(key: FieldKey): String? =
    this?.let { runCatching { getFirst(key) }.getOrNull()?.clean() }

private fun Tag?.joinedText(key: FieldKey): String? {
    if (this == null) return null
    val values = runCatching { getAll(key) }.getOrNull()?.mapNotNull { it.clean() }.orEmpty()
    return if (values.isNotEmpty()) values.joinToString(";") else firstText(key)
}

private fun VorbisStyleComments?.joinedComments(key: String): String? =
    this?.getComments(key)?.mapNotNull { it.clean() }?.takeIf { it.isNotEmpty() }?.joinToString(";")

private fun parsePositiveInt(raw: String?): Int? =
    raw?.trim()?.takeWhile { it.isDigit() }?.toIntOrNull()?.takeIf { it > 0 }

private fun parseIsrc(raw: String?): String? {
    val cleaned = raw?.trim()?.replace("-", "")?.uppercase(Locale.ROOT) ?: return null
    return cleaned.takeIf { it.length == 12 && it.all { c -> c in 'A'..'Z' || c in '0'..'9' } }
}

private fun dimensionsAllowed(w: Int, h: Int): Boolean =
    w > 0 &&
        h > 0 &&
        w.toLong() * h <= MAX_PIXELS &&
        max(w, h).toLong() <= min(w, h).toLong() * MAX_ASPECT_RATIO

private fun targetSize(w: Int, h: Int, maxShortSide: Int): Pair<Int, Int> {
    val shortSide = min(w, h)
    if (shortSide <= maxShortSide) return w to h
    val longSide =
        ((max(w, h).toLong() * maxShortSide + shortSide / 2) / shortSide).toInt().coerceAtLeast(1)
    return if (w <= h) maxShortSide to longSide else longSide to maxShortSide
}

private const val OGG_MAGIC_LE = 0x5367674F // "OggS" in little-endian

/** Reads the final Ogg granule position from the file tail to avoid scanning whole Opus streams. */
private fun readLastOggGranulePosition(file: File, expectedSerial: Int): Long? = runCatching {
    RandomAccessFile(file, "r").use { raf ->
        val len = raf.length()
        if (len < 27L) return null
        val windowSize = min(len, OGG_TAIL_WINDOW_BYTES).toInt()
        val buf = ByteArray(windowSize)
        raf.seek(len - windowSize)
        raf.readFully(buf)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        for (i in (windowSize - 27) downTo 0) {
            if (bb.getInt(i) != OGG_MAGIC_LE || buf[i + 4] != 0.toByte()) continue
            val tableEnd = i + 27 + (buf[i + 26].toInt() and 0xFF)
            if (tableEnd > windowSize) continue
            var payloadLen = 0
            for (s in (i + 27) until tableEnd) payloadLen += buf[s].toInt() and 0xFF
            if (tableEnd + payloadLen <= windowSize && bb.getInt(i + 14) == expectedSerial) {
                val granule = bb.getLong(i + 6)
                if (granule >= 0L) return granule
            }
        }
        null
    }
}
    .getOrNull()

/** Validates header lengths of a base64 FLAC picture block before allocating the image bytes. */
internal fun decodeFlacPictureBlockBase64(base64: String): ByteArray? {
    if (base64.isEmpty() || base64.length > MAX_FLAC_PICTURE_BASE64_CHARS) return null
    val ascii =
        object : InputStream() {
            var pos = 0

            override fun read(): Int =
                if (pos >= base64.length) -1
                else base64[pos++].code.let { if (it <= 0x7F) it else '?'.code }
        }
    return runCatching {
        Base64.getMimeDecoder().wrap(ascii).use { decoded ->
            val data = DataInputStream(decoded)
            data.readInt() // picture type
            val mimeLen = data.readInt()
            if (mimeLen !in 0..MAX_FLAC_HEADER_FIELD) return null
            data.skipNBytes(mimeLen.toLong())
            val descLen = data.readInt()
            if (descLen !in 0..MAX_FLAC_HEADER_FIELD) return null
            data.skipNBytes(descLen.toLong())
            repeat(4) { data.readInt() } // width, height, color depth, indexed colors
            val dataLen = data.readInt()
            if (dataLen !in 1..MAX_COVER_BYTES) return null
            ByteArray(dataLen).also { data.readFully(it) }
        }
    }
        .getOrNull()
}
