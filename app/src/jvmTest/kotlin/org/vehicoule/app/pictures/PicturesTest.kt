package org.vehicoule.app.pictures

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.PlatformContext
import coil3.disk.DiskCache
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.FileSystem.Companion.SYSTEM
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Sink
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.vehicoule.api.Answer
import org.vehicoule.api.Cover
import org.vehicoule.api.Problem

@OptIn(ExperimentalCoroutinesApi::class)
class PicturesTest {
    private val folder = Files.createTempDirectory("covers")
    private val asked = mutableListOf<String>()
    private val answers = mutableMapOf<String, ByteArray>()
    private val connected = MutableStateFlow(true)

    private fun cover(address: String): Answer<ByteArray> {
        asked += address
        return answers[address]?.let { Answer.Ok(it) } ?: Answer.Failed(Problem.OFFLINE)
    }

    private fun pictures(files: FileSystem = FileSystem.SYSTEM): Pictures {
        val disk = DiskCache.Builder().fileSystem(files).directory(folder.toOkioPath()).build()
        return Pictures(PlatformContext.INSTANCE, ::cover, connected, disk).also { disks += disk }
    }

    private val disks = mutableListOf<DiskCache>()

    /** What the window of the app does when it opens. */
    @OptIn(InternalComposeUiApi::class)
    @BeforeTest
    fun draw() = registerSkikoComposeImplementation()

    @AfterTest
    fun clean() {
        disks.forEach { it.shutdown() }
        folder.toFile().deleteRecursively()
    }

    /** Red on the left, blue on the right. */
    private fun twoColours(width: Int, height: Int): ByteArray {
        val image = ImageBitmap(width, height)
        val canvas = Canvas(image)
        val paint = Paint().apply { color = Color.Red }
        canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), paint)
        paint.color = Color.Blue
        canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), paint)
        val encoded = Image.makeFromBitmap(image.asSkiaBitmap())
        return assertNotNull(encoded.encodeToData(EncodedImageFormat.PNG)).bytes
    }

    private val round = Finish.Cut(CircleShape, Density(2f), LayoutDirection.Ltr)

    @Test
    fun aCoverFillsItsPlaceWithItsCornersCut() = runTest {
        answers[URL] = twoColours(800, 400)
        val image = assertNotNull(pictures().read(Picture(URL, IntSize(100, 100), round)))
        assertEquals(IntSize(100, 100), IntSize(image.width, image.height))
        val seen = image.toPixelMap()
        assertEquals(Color.Transparent, seen[0, 0])
        assertEquals(Color.Red, seen[20, 50])
        assertEquals(Color.Blue, seen[80, 50])
    }

    @Test
    fun aWholeCoverIsDecodedAtTheSizeOfItsPlace() = runTest {
        answers[URL] = twoColours(800, 400)
        val picture = Picture(URL, IntSize(100, 100), Finish.Whole)
        val image = assertNotNull(pictures().read(picture))
        assertEquals(IntSize(200, 100), IntSize(image.width, image.height))
    }

    /** Skia copies all the pixels of one that could still change, each time it is drawn. */
    @Test
    fun noCoverCanChangeOnceRead() = runTest {
        answers[URL] = twoColours(300, 300)
        val pictures = pictures()
        for (finish in listOf(Finish.Whole, Finish.Blurred, round)) {
            val picture = Picture(URL, IntSize(100, 100), finish)
            assertTrue(assertNotNull(pictures.read(picture)).asSkiaBitmap().isImmutable, "$finish")
            assertTrue(assertNotNull(pictures.kept(picture)).asSkiaBitmap().isImmutable, "$finish")
        }
    }

    @Test
    fun whatWasReadIsThereWithoutWaiting() = runTest {
        answers[URL] = twoColours(300, 300)
        val pictures = pictures()
        val picture = Picture(URL, IntSize(100, 100), round)
        assertNull(pictures.kept(picture))
        assertNotNull(pictures.read(picture))
        assertNotNull(pictures.kept(picture))
        // Another size or another shape is another picture.
        assertNull(pictures.kept(picture.copy(size = IntSize(50, 50))))
        assertNull(pictures.kept(picture.copy(finish = Finish.Blurred)))
    }

    @Test
    fun theNetworkIsAskedOnceEvenAfterARestart() = runTest {
        answers[URL] = twoColours(300, 300)
        assertNotNull(pictures().read(Picture(URL, IntSize(100, 100), round)))
        disks.forEach { it.shutdown() }
        val pictures = pictures()
        assertNotNull(pictures.read(Picture(URL, IntSize(200, 200), round)))
        assertNotNull(pictures.read(Picture(URL, IntSize(64, 64), Finish.Blurred)))
        assertEquals(listOf(URL), asked)
    }

    @Test
    fun aFullDiskStillShowsTheCoverAndKeepsItOnceThereIsRoom() = runTest {
        answers[URL] = twoColours(300, 300)
        var full = true
        val files =
            object : ForwardingFileSystem(SYSTEM) {
                override fun sink(file: Path, mustCreate: Boolean): Sink {
                    if (full) throw IOException("full")
                    return super.sink(file, mustCreate)
                }
            }
        val pictures = pictures(files)
        assertNotNull(pictures.read(Picture(URL, IntSize(100, 100), round)))
        full = false
        assertNotNull(pictures.read(Picture(URL, IntSize(50, 50), round)))
        assertNotNull(pictures.read(Picture(URL, IntSize(64, 64), round)))
        assertEquals(listOf(URL, URL), asked)
    }

    @Test
    fun aSmallPictureIsNotEnlargedInMemory() = runTest {
        answers[URL] = twoColours(80, 80)
        val image = pictures().read(Picture(URL, IntSize(1000, 1000), Finish.Whole))
        assertEquals(80, assertNotNull(image).width)
        // A cut one has the size of its place: that is where its corners are.
        val cut = pictures().read(Picture(URL, IntSize(100, 100), round))
        assertEquals(100, assertNotNull(cut).width)
    }

    @Test
    fun aFileOfTheDeviceIsNotCopied() = runTest {
        answers[FILE] = twoColours(300, 300)
        assertNotNull(pictures().read(Picture(FILE, IntSize(100, 100), round)))
        assertNotNull(pictures().read(Picture(FILE, IntSize(100, 100), round)))
        assertEquals(listOf(FILE, FILE), asked)
    }

    @Test
    fun whatIsNotAPictureShowsNothing() = runTest {
        val pictures = pictures()
        answers[FILE] = "<html>".encodeToByteArray()
        assertNull(pictures.read(Picture(FILE, IntSize(100, 100), round)))
        // Only its first bytes say so: 30,000 pixels on each side.
        answers[FILE] =
            twoColours(1, 1).also {
                for (at in listOf(16, 20)) byteArrayOf(0, 0, 0x75, 0x30).copyInto(it, at)
                val crc = java.util.zip.CRC32().apply { update(it, 12, 17) }.value
                for (i in 0..3) it[29 + i] = (crc shr (24 - i * 8)).toByte()
            }
        assertTrue(tooLarge(answers.getValue(FILE)))
        assertTrue(tooLarge("<html>".encodeToByteArray()))
        assertNull(pictures.read(Picture(FILE, IntSize(100, 100), round)))
    }

    @Test
    fun theRowsOfAnAlbumReadItsCoverOnce() = runTest {
        answers[FILE] = twoColours(300, 300)
        val pictures = pictures()
        val picture = Picture(FILE, IntSize(100, 100), round)
        val rows = List(6) { async { pictures.read(picture) } }
        runCurrent()
        // The first one scrolls away: another one reads it in its place.
        rows[0].cancel()
        assertTrue(rows.drop(1).awaitAll().all { it != null })
        assertTrue(asked.size <= 2, "$asked")
        asked.clear()
        // Nothing is left of what failed: it can be asked again.
        val other = Picture(FILE, IntSize(140, 140), round)
        answers[FILE] = "<html>".encodeToByteArray()
        assertNull(pictures.read(other))
        answers[FILE] = twoColours(300, 300)
        assertNotNull(pictures.read(other))
    }

    @Test
    fun aListAsksForTheSmallPicture() {
        val cover = Cover("large", "small")
        fun address(side: Int, of: Cover = cover) = Picture(of, IntSize(side, side), round).address
        assertEquals("small", address(168))
        assertEquals("large", address(600))
        assertEquals("large", address(168, Cover("large")))
    }

    @Test
    fun aFailureIsTriedOnceMoreThenWhenTheNetworkIsBack() = runTest {
        val pictures = pictures()
        assertFalse(pictures.again(soon = true))
        assertEquals(5_000, currentTime)
        val back = async { pictures.again(soon = false) }
        runCurrent()
        assertTrue(back.isActive)
        connected.value = false
        runCurrent()
        assertTrue(back.isActive)
        connected.value = true
        assertTrue(back.await())
        assertEquals(5_000, currentTime)
    }

    @Test
    fun aNetworkThatGoesSoonAfterAFailureIsWaitedFor() = runTest {
        val back = async { pictures().again(soon = true) }
        testScheduler.advanceTimeBy(1_000)
        connected.value = false
        testScheduler.advanceTimeBy(60_000)
        assertTrue(back.isActive)
        connected.value = true
        assertTrue(back.await())
    }

    @Test
    fun withoutANetworkItWaitsForOneAndNoLonger() = runTest {
        connected.value = false
        val back = async { pictures().again(soon = true) }
        testScheduler.advanceTimeBy(60_000)
        assertTrue(back.isActive)
        connected.value = true
        // It may not answer yet: once more soon after.
        assertTrue(back.await())
        assertEquals(60_000, currentTime)
    }

    private companion object {
        const val URL = "https://pictures.example/a.png"
        const val FILE = "cover:abc"
    }
}
