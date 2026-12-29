package org.vehicoule.desktop

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.gagravarr.opus.OpusAudioData
import org.gagravarr.opus.OpusFile
import org.gagravarr.opus.OpusInfo
import org.gagravarr.opus.OpusTags
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.jaudiotagger.tag.images.StandardArtwork
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

class DiskFoldersCoverTest {
    @Test
    fun coverPrefersEmbeddedFallsBackToSiblingScalesAndDeduplicates() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)

            // Embedded picture wins over sibling cover.jpg.
            val dir1 = File(root, "emb").apply { mkdirs() }
            val embeddedPng =
                makeImageBytes(2_400, 1_200, EncodedImageFormat.PNG, color = 0xFF112233.toInt())
            val siblingJpg =
                makeImageBytes(600, 600, EncodedImageFormat.JPEG, color = 0xFFAA4422.toInt())
            File(dir1, "cover.jpg").writeBytes(siblingJpg)

            val track1 = File(dir1, "01.mp3").apply { writeBytes(minimalMp3Bytes()) }
            val track2 = File(dir1, "02.mp3").apply { writeBytes(minimalMp3Bytes()) }
            for (track in listOf(track1, track2)) {
                val audio = AudioFileIO.read(track)
                val tag = ID3v24Tag()
                tag.setField(
                    StandardArtwork().apply {
                        binaryData = embeddedPng
                        mimeType = "image/png"
                        pictureType = 3
                    },
                )
                audio.tag = tag
                audio.commit()
            }

            val cover1 = folders.cover(foundFile(track1))
            val cover2 = folders.cover(foundFile(track2))
            assertNotNull(cover1)
            assertEquals(cover1, cover2)

            val hash = cover1.large.removePrefix("cover:").removeSuffix("-l")
            assertEquals("cover:$hash-s", cover1.small)
            val largeFile = File(covers, "$hash-l.jpg")
            val smallFile = File(covers, "$hash-s.jpg")
            assertTrue(largeFile.isFile)
            assertTrue(smallFile.isFile)
            assertEquals(setOf("$hash-l.jpg", "$hash-s.jpg"), covers.list()?.toSet())

            val (lw, lh) = imageDimensions(largeFile.readBytes())
            val (sw, sh) = imageDimensions(smallFile.readBytes())
            assertEquals(1_080, min(lw, lh))
            assertEquals(2_160, lw)
            assertEquals(256, min(sw, sh))
            assertEquals(512, sw)

            // Track without embedded picture uses sibling FOLDER.WEBP and does not upscale small
            // images.
            val dir2 = File(root, "sib").apply { mkdirs() }
            val smallWebp =
                makeImageBytes(200, 100, EncodedImageFormat.WEBP, color = 0xFF229944.toInt())
            File(dir2, "FOLDER.WEBP").writeBytes(smallWebp)
            val track3 = File(dir2, "03.mp3").apply { writeBytes(minimalMp3Bytes()) }

            val cover3 = folders.cover(foundFile(track3))
            assertNotNull(cover3)
            assertNotEquals(cover1, cover3)
            val hash3 = cover3.large.removePrefix("cover:").removeSuffix("-l")
            assertEquals(200 to 100, imageDimensions(File(covers, "$hash3-l.jpg").readBytes()))
            assertEquals(200 to 100, imageDimensions(File(covers, "$hash3-s.jpg").readBytes()))
        }
    }

    @Test
    fun coverReadsOpusMetadataBlockPicture() = runBlocking {
        withTempDirs { root, covers ->
            val opusCover =
                makeImageBytes(400, 400, EncodedImageFormat.PNG, color = 0xFF445566.toInt())
            val opus = File(root, "art.opus")
            val info =
                OpusInfo().apply {
                    numChannels = 2
                    setSampleRate(48_000L)
                }
            val tags =
                OpusTags().apply {
                    addComment(
                        "METADATA_BLOCK_PICTURE",
                        encodeFlacPictureBlockBase64("image/png", 400, 400, opusCover),
                    )
                }
            opus.outputStream().use { out ->
                OpusFile(out, info, tags).use { file ->
                    val packet =
                        OpusAudioData(byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte()))
                    packet.setGranulePosition(48_000L + info.preSkip.toLong())
                    file.writeAudioData(packet)
                }
            }
            val cover = DiskFolders(covers).cover(foundFile(opus))
            assertNotNull(cover)
            assertTrue(cover.large.startsWith("cover:"))
            assertTrue(cover.large.endsWith("-l"))
            assertTrue(cover.small!!.endsWith("-s"))
        }
    }

    @Test
    fun coverRefusesGiantHeaderExtremeAspectBrokenAndOversizedPictures() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)

            // Giant header: 20,000 x 20,000 PNG (400M pixels > 64M) in under 100 bytes.
            val giantDir = File(root, "giant").apply { mkdirs() }
            val giantTrack = File(giantDir, "a.mp3").apply { writeBytes(minimalMp3Bytes()) }
            File(giantDir, "cover.png").writeBytes(fakePngWithHeader(20_000, 20_000))
            assertNull(folders.cover(foundFile(giantTrack)))

            // Extreme aspect ratio: 1700 x 100 (> 16:1) PNG header.
            val stripDir = File(root, "strip").apply { mkdirs() }
            val stripTrack = File(stripDir, "b.mp3").apply { writeBytes(minimalMp3Bytes()) }
            File(stripDir, "front.png").writeBytes(fakePngWithHeader(1_700, 100))
            assertNull(folders.cover(foundFile(stripTrack)))

            // Corrupt picture bytes.
            val brokenDir = File(root, "broken").apply { mkdirs() }
            val brokenTrack = File(brokenDir, "c.mp3").apply { writeBytes(minimalMp3Bytes()) }
            File(brokenDir, "cover.jpg").writeBytes("not a jpeg at all".encodeToByteArray())
            assertNull(folders.cover(foundFile(brokenTrack)))

            // Picture over 16 MB.
            val hugeDir = File(root, "huge").apply { mkdirs() }
            val hugeTrack = File(hugeDir, "d.mp3").apply { writeBytes(minimalMp3Bytes()) }
            File(hugeDir, "cover.jpg").writeBytes(ByteArray((16 shl 20) + 1))
            assertNull(folders.cover(foundFile(hugeTrack)))

            // FLAC picture block base64 rejects oversized dataLen before allocation.
            val oversizedHeader =
                ByteBuffer.allocate(32)
                    .order(ByteOrder.BIG_ENDIAN)
                    .putInt(3)
                    .putInt(0)
                    .putInt(0)
                    .putInt(100)
                    .putInt(100)
                    .putInt(24)
                    .putInt(0)
                    .putInt((16 shl 20) + 1)
                    .array()
            assertNull(
                decodeFlacPictureBlockBase64(Base64.getEncoder().encodeToString(oversizedHeader)),
            )
            assertEquals(emptyList(), covers.list()?.toList().orEmpty())
        }
    }

    private fun encodeFlacPictureBlockBase64(
        mime: String,
        width: Int,
        height: Int,
        data: ByteArray,
    ): String {
        val mimeBytes = mime.toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream()
        fun writeInt(v: Int) =
            out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array())
        writeInt(3)
        writeInt(mimeBytes.size)
        out.write(mimeBytes)
        writeInt(0)
        writeInt(width)
        writeInt(height)
        writeInt(24)
        writeInt(0)
        writeInt(data.size)
        out.write(data)
        return Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private fun makeImageBytes(
        width: Int,
        height: Int,
        format: EncodedImageFormat,
        color: Int = 0xFF3F51B5.toInt(),
    ): ByteArray =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.clear(color)
            Paint().use { paint ->
                paint.color = 0xFFFFC107.toInt()
                surface.canvas.drawRect(
                    Rect.makeXYWH(width * 0.2f, height * 0.2f, width * 0.6f, height * 0.6f),
                    paint,
                )
            }
            surface.makeImageSnapshot().use { snapshot ->
                snapshot.encodeToData(format, 90)!!.use { it.bytes }
            }
        }

    private fun imageDimensions(bytes: ByteArray): Pair<Int, Int> =
        Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { codec -> codec.width to codec.height }
        }

    /** Valid PNG signature + IHDR declaring [width] x [height] with no pixel payload. */
    private fun fakePngWithHeader(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr =
            ByteBuffer.allocate(13)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(width)
                .putInt(height)
                .put(8)
                .put(2)
                .put(0)
                .put(0)
                .put(0)
                .array()
        writePngChunk(out, "IHDR", ihdr)
        writePngChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc =
            CRC32().apply {
                update(typeBytes)
                update(data)
            }
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        out.write(
            ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc.value.toInt()).array(),
        )
    }
}
