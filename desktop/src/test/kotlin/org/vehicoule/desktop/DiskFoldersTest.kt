package org.vehicoule.desktop

import com.sun.management.UnixOperatingSystemMXBean
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.gagravarr.opus.OpusAudioData
import org.gagravarr.opus.OpusFile
import org.gagravarr.opus.OpusInfo
import org.gagravarr.opus.OpusTags
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.vehicoule.engine.FolderLost
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Tags

class DiskFoldersTest {
    @Test
    fun containsFollowsPathsAndLinks() = runBlocking {
        withTempDirs { root, covers ->
            val jazz = File(root, "Music/Jazz").apply { mkdirs() }
            val music = jazz.parentFile
            val other = File(root, "Music 2").apply { mkdirs() }
            val link = File(root, "link")
            Files.createSymbolicLink(link.toPath(), jazz.toPath())
            val folders = DiskFolders(covers)
            assertTrue(folders.contains(music.path, music.path))
            assertTrue(folders.contains(music.path, jazz.path))
            assertTrue(folders.contains(music.path, link.path))
            assertFalse(folders.contains(jazz.path, music.path))
            assertFalse(folders.contains(music.path, other.path))
            // An unplugged drive.
            assertTrue(folders.contains("/gone/drive", "/gone/drive/Jazz"))
        }
    }

    @Test
    fun listWalksAudioIgnoresHiddenAndHandlesSymlinkLoops() = runBlocking {
        withTempDirs { root, covers ->
            val sub = File(root, "Album").apply { mkdirs() }
            val hiddenDir = File(root, ".hidden").apply { mkdirs() }
            val a = File(root, "01.MP3").apply { writeBytes(minimalMp3Bytes()) }
            val b = File(sub, "02.FlAc").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val c = File(sub, "03.opus").apply { writeBytes(byteArrayOf(4, 5)) }
            val d = File(sub, "04.wav").apply { writeBytes(minimalWavBytes(1_000)) }
            val e = File(sub, "05.m4a").apply { writeBytes(byteArrayOf(6)) }
            val f = File(sub, "06.aac").apply { writeBytes(byteArrayOf(7)) }
            val g = File(sub, "07.ogg").apply { writeBytes(byteArrayOf(8)) }
            val h = File(sub, "08.OGA").apply { writeBytes(byteArrayOf(9)) }
            File(root, "notes.txt").writeText("ignored")
            File(root, ".dotfile.mp3").writeBytes(minimalMp3Bytes())
            File(hiddenDir, "secret.mp3").writeBytes(minimalMp3Bytes())

            // Symlink loops back to root and parent, plus a duplicate file symlink.
            Files.createSymbolicLink(File(sub, "loop_root").toPath(), root.toPath())
            Files.createSymbolicLink(File(sub, "loop_sub").toPath(), sub.toPath())
            Files.createSymbolicLink(File(sub, "dup.mp3").toPath(), a.toPath())

            val listing = DiskFolders(covers).list(root.absolutePath)
            assertTrue(listing.complete)
            val expected =
                listOf(a, b, c, d, e, f, g, h)
                    .map { it.toPath().toAbsolutePath().normalize().toString() }
                    .toSet()
            assertEquals(expected, listing.files.map { it.location }.toSet())
            val foundA = listing.files.first { it.name == "01.MP3" }
            val foundB = listing.files.first { it.name == "02.FlAc" }
            assertEquals(root.toPath().toAbsolutePath().normalize().toString(), foundA.parent)
            assertEquals(sub.toPath().toAbsolutePath().normalize().toString(), foundB.parent)
            assertEquals(a.length(), foundA.bytes)
        }
    }

    @Test
    fun listHandlesUnreadableRootAndSubfolder() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)
            assertFailsWith<FolderLost> { folders.list(File(root, "missing").absolutePath) }

            val regular = File(root, "song.mp3").apply { writeBytes(minimalMp3Bytes()) }
            assertFailsWith<FolderLost> { folders.list(regular.absolutePath) }

            val readableSub = File(root, "open").apply { mkdirs() }
            val lockedSub = File(root, "locked").apply { mkdirs() }
            val openSong = File(readableSub, "ok.wav").apply { writeBytes(minimalWavBytes(500)) }
            File(lockedSub, "hidden_inside.wav").writeBytes(minimalWavBytes(500))

            whileLocked(lockedSub) {
                val partial = folders.list(root.absolutePath)
                assertFalse(partial.complete)
                val openLoc = openSong.toPath().toAbsolutePath().normalize().toString()
                assertTrue(partial.files.any { it.location == openLoc })

                // Locked root itself throws FolderLost.
                assertFailsWith<FolderLost> { folders.list(lockedSub.absolutePath) }
            }
        }
    }

    @Test
    fun listIsCancellable() = runBlocking {
        withTempDirs { root, covers ->
            val job = launch {
                cancel()
                assertFailsWith<CancellationException> {
                    DiskFolders(covers).list(root.absolutePath)
                }
            }
            job.join()
            assertTrue(job.isCancelled)
        }
    }

    @Test
    fun tagsReadsMp3WavAndOpusWithNormalizationAndNeverWritesUserFile() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)

            // MP3 with ID3v2.4 tags, multiple artists, slash track, date year, dashed ISRC,
            // read-only.
            val mp3 = File(root, "track.mp3").apply { writeBytes(minimalMp3Bytes()) }
            val mp3Audio = AudioFileIO.read(mp3)
            mp3Audio.tag =
                ID3v24Tag().apply {
                    setField(FieldKey.TITLE, "  Midnight Signal  ")
                    setField(FieldKey.ARTIST, "First Artist")
                    addField(FieldKey.ARTIST, "  Second Artist ")
                    setField(FieldKey.ALBUM, "  Night Drive ")
                    setField(FieldKey.ALBUM_ARTIST, "Various, Friends & Co")
                    setField(FieldKey.TRACK, "3")
                    setField(FieldKey.TRACK_TOTAL, "12")
                    setField(FieldKey.DISC_NO, "2")
                    setField(FieldKey.DISC_TOTAL, "2")
                    setField(FieldKey.YEAR, "2013-05-02")
                    setField(FieldKey.ISRC, " us-rc1-76-07839 ")
                }
            mp3Audio.commit()
            val mp3Before = mp3.readBytes()
            mp3.setReadOnly()

            val mp3Tags = folders.tags(foundFile(mp3))
            assertEquals("Midnight Signal", mp3Tags.title)
            assertEquals("First Artist;Second Artist", mp3Tags.artist)
            assertEquals("Night Drive", mp3Tags.album)
            assertEquals("Various, Friends & Co", mp3Tags.albumArtist)
            assertEquals(3, mp3Tags.number)
            assertEquals(2, mp3Tags.disc)
            assertEquals(2013, mp3Tags.year)
            assertEquals("USRC17607839", mp3Tags.isrc)
            assertNotNull(mp3Tags.durationMs)
            assertTrue(mp3Tags.durationMs!! > 0L)
            assertTrue(mp3Before.contentEquals(mp3.readBytes()))

            // WAV with empty text, zero numbers, and invalid ISRC.
            val wav = File(root, "zero.wav").apply { writeBytes(minimalWavBytes(1_000)) }
            val wavAudio = AudioFileIO.read(wav)
            wavAudio.tagOrCreateAndSetDefault.apply {
                setField(FieldKey.TITLE, "   ")
                setField(FieldKey.ARTIST, "Solo & Duo")
                setField(FieldKey.TRACK, "0/10")
                setField(FieldKey.DISC_NO, "0")
                setField(FieldKey.YEAR, "0")
                setField(FieldKey.ISRC, "SHORT123")
            }
            wavAudio.commit()

            val wavTags = folders.tags(foundFile(wav))
            assertNull(wavTags.title)
            assertEquals("Solo & Duo", wavTags.artist)
            assertNull(wavTags.number)
            assertNull(wavTags.disc)
            assertNull(wavTags.year)
            assertNull(wavTags.isrc)
            assertNotNull(wavTags.durationMs)
            assertTrue(wavTags.durationMs!! in 900L..1_100L)

            // Opus written via vorbis-java with multiple artists, ISRC, date, and duration.
            val opus = File(root, "drift.opus")
            val info =
                OpusInfo().apply {
                    numChannels = 2
                    setSampleRate(48_000L)
                    preSkip = 312
                }
            val tags =
                OpusTags().apply {
                    addComment("TITLE", "  Twilight Drift ")
                    addComment("ARTIST", "Alpha")
                    addComment("ARTIST", "Beta")
                    addComment("ALBUM", "Opus Sessions")
                    addComment("ALBUMARTIST", "Alpha")
                    addComment("TRACKNUMBER", "4/8")
                    addComment("DISCNUMBER", "1/1")
                    addComment("DATE", "2024-11-09")
                    addComment("ISRC", "gb-aye-67-00149")
                }
            opus.outputStream().use { out ->
                OpusFile(out, info, tags).use { file ->
                    file.setMaxPacketsPerPage(-1)
                    val packet =
                        OpusAudioData(byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte()))
                    packet.setGranulePosition(48_000L * 2 + info.preSkip.toLong())
                    file.writeAudioData(packet)
                }
            }

            val opusTags = folders.tags(foundFile(opus))
            assertEquals("Twilight Drift", opusTags.title)
            assertEquals("Alpha;Beta", opusTags.artist)
            assertEquals("Opus Sessions", opusTags.album)
            assertEquals("Alpha", opusTags.albumArtist)
            assertEquals(4, opusTags.number)
            assertEquals(1, opusTags.disc)
            assertEquals(2024, opusTags.year)
            assertEquals("GBAYE6700149", opusTags.isrc)
            assertEquals(2_000L, opusTags.durationMs)
        }
    }

    @Test
    fun tagsReturnsEmptyForNonAudioAndThrowsIOExceptionWhenUnopenable() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)
            for (name in listOf("not_audio.mp3", "not_audio.flac", "not_audio.opus", "empty.wav")) {
                val file = File(root, name)
                if (name.startsWith("empty")) file.writeBytes(ByteArray(0))
                else file.writeBytes("this is plain text, not audio".encodeToByteArray())
                assertEquals(Tags(), folders.tags(foundFile(file)), "expected empty tags for $name")
            }

            assertFailsWith<IOException> { folders.tags(foundFile(File(root, "gone.mp3"))) }

            val locked = File(root, "locked.mp3").apply { writeBytes(minimalMp3Bytes()) }
            whileLocked(locked) {
                assertFailsWith<IOException> { folders.tags(foundFile(locked)) }
            }
        }
    }

    @Test
    fun aLinkToADiskThatIsGoneLeavesTheListIncomplete() = runBlocking {
        withTempDirs { root, covers ->
            val disk = File(root, ".disk").apply { mkdirs() }
            File(disk, "song.mp3").writeBytes(minimalMp3Bytes())
            Files.createSymbolicLink(File(root, "Disk").toPath(), disk.toPath())
            assertEquals(1, DiskFolders(covers).list(root.path).files.size)

            disk.deleteRecursively()
            assertFalse(DiskFolders(covers).list(root.path).complete)
        }
    }

    @Test
    fun damagedFilesNeitherFillTheMemoryNorStayOpen() = runBlocking {
        withTempDirs { root, covers ->
            val folders = DiskFolders(covers)
            // A picture block of 40 bytes whose type name claims to take 2 GB.
            val picture = ByteBuffer.allocate(40).putInt(3).putInt(Int.MAX_VALUE - 8).array()
            val info =
                ByteArray(34).also {
                    it[10] = 0x0A.toByte()
                    it[12] = 0x42
                }
            val flac = File(root, "huge.flac")
            flac.writeBytes(
                "fLaC".toByteArray() +
                    byteArrayOf(0, 0, 0, 34) +
                    info +
                    byteArrayOf(0x86.toByte(), 0, 0, 40) +
                    picture +
                    ByteArray(8_000),
            )
            assertEquals(null, folders.tags(foundFile(flac)).title)

            val opus = File(root, "broken.opus").apply { writeBytes(ByteArray(5_000)) }
            val before = openFiles()
            repeat(50) { folders.tags(foundFile(opus)) }
            assertTrue(openFiles() - before < 25, "files stay open")
            // Windows does not count them, but refuses to delete one that is open.
            assertTrue(opus.delete(), "the file stays open")
        }
    }

    private fun openFiles(): Long =
        (ManagementFactory.getOperatingSystemMXBean() as? UnixOperatingSystemMXBean)
            ?.openFileDescriptorCount ?: 0

    @Test
    fun operationsRunOnIoDispatcher() = runBlocking {
        withTempDirs { root, covers ->
            File(root, "tone.wav").writeBytes(minimalWavBytes(500))
            val folders = DiskFolders(covers)
            val callerDispatcher =
                Executors.newSingleThreadExecutor { r -> Thread(r, "caller-only") }
                    .asCoroutineDispatcher()
            try {
                runBlocking(callerDispatcher) {
                    assertTrue(Thread.currentThread().name.startsWith("caller-only"))
                    val listing = folders.list(root.absolutePath)
                    assertEquals(1, listing.files.size)
                    val tags = folders.tags(listing.files.single())
                    assertNotNull(tags.durationMs)
                    assertTrue(Thread.currentThread().name.startsWith("caller-only"))
                }
            } finally {
                callerDispatcher.close()
            }
        }
    }
}

internal suspend fun withTempDirs(block: suspend (root: File, covers: File) -> Unit) {
    val base = Files.createTempDirectory("vehicoule-diskfolders-test").toFile()
    val root = File(base, "music").apply { mkdirs() }
    val covers = File(base, "covers").apply { mkdirs() }
    try {
        block(root, covers)
    } finally {
        base.walkBottomUp().forEach { f ->
            try {
                if (!Files.isSymbolicLink(f.toPath())) restoreOwnerPermissions(f)
            } catch (_: Exception) {}
            f.delete()
        }
    }
}

/** Skipped on Windows, which has no such permissions. */
private inline fun whileLocked(file: File, block: () -> Unit) {
    if ("posix" !in file.toPath().fileSystem.supportedFileAttributeViews()) return
    Files.setPosixFilePermissions(file.toPath(), emptySet())
    try {
        block()
    } finally {
        restoreOwnerPermissions(file)
    }
}

private fun restoreOwnerPermissions(file: File) {
    Files.setPosixFilePermissions(
        file.toPath(),
        setOf(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
        ),
    )
}

internal fun foundFile(file: File): FoundFile {
    val abs = file.toPath().toAbsolutePath().normalize()
    return FoundFile(
        location = abs.toString(),
        name = file.name,
        parent = abs.parent.toString(),
        bytes = file.length(),
        modifiedAtMs = file.lastModified(),
    )
}

/** Minimal valid 16-bit mono 8 kHz PCM WAV file. */
internal fun minimalWavBytes(durationMs: Int): ByteArray {
    val sampleRate = 8_000
    val dataBytes = (sampleRate * 2 * durationMs) / 1_000
    val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    buf.put("RIFF".toByteArray(Charsets.US_ASCII))
    buf.putInt(36 + dataBytes)
    buf.put("WAVE".toByteArray(Charsets.US_ASCII))
    buf.put("fmt ".toByteArray(Charsets.US_ASCII))
    buf.putInt(16)
    buf.putShort(1)
    buf.putShort(1)
    buf.putInt(sampleRate)
    buf.putInt(sampleRate * 2)
    buf.putShort(2)
    buf.putShort(16)
    buf.put("data".toByteArray(Charsets.US_ASCII))
    buf.putInt(dataBytes)
    return buf.array()
}

/** Minimal valid MPEG-1 Layer III 128 kbps 44.1 kHz CBR frames. */
internal fun minimalMp3Bytes(frames: Int = 10): ByteArray {
    val frameSize = 417
    val out = ByteArray(frameSize * frames)
    for (i in 0 until frames) {
        val offset = i * frameSize
        out[offset] = 0xFF.toByte()
        out[offset + 1] = 0xFB.toByte()
        out[offset + 2] = 0x90.toByte()
        out[offset + 3] = 0x00.toByte()
    }
    return out
}
