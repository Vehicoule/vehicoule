package org.vehicoule.desktop

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale
import kotlin.io.path.createTempDirectory
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.jaudiotagger.tag.images.StandardArtwork
import org.jetbrains.skia.EncodedImageFormat
import org.vehicoule.api.Answer
import org.vehicoule.api.Shared
import org.vehicoule.api.Theme
import org.vehicoule.api.Universe
import org.vehicoule.app.App
import org.vehicoule.app.Incoming
import org.vehicoule.app.IncomingInbox
import org.vehicoule.app.Pickers
import org.vehicoule.app.pictures.picturesOf
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.Media
import org.vehicoule.engine.Network
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.Sound
import org.vehicoule.engine.SoundEvent
import org.vehicoule.engine.localEngine

/** The screens on the real engine, with a folder of made-up songs. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ScreensTest {
    private fun song(folder: File, album: String, artist: String, number: Int, cover: ByteArray) {
        val file = File(folder, "$album $number.mp3").apply { writeBytes(minimalMp3Bytes(600)) }
        val audio = AudioFileIO.read(file)
        audio.tag =
            ID3v24Tag().apply {
                setField(FieldKey.TITLE, "Song $number by $artist")
                setField(FieldKey.ALBUM, album)
                setField(FieldKey.ARTIST, artist)
                setField(FieldKey.ALBUM_ARTIST, artist)
                setField(FieldKey.TRACK, "$number")
                setField(
                    StandardArtwork().apply {
                        binaryData = cover
                        mimeType = "image/png"
                        pictureType = 3
                    },
                )
            }
        audio.commit()
    }

    private object Silence : Sound {
        override val events: Flow<SoundEvent> = emptyFlow()

        override fun load(load: Long, media: Media, startMs: Long, play: Boolean) = Unit

        override fun prepare(load: Long, media: Media?) = Unit

        override fun play() = Unit

        override fun pause() = Unit

        override fun seek(seek: Long, positionMs: Long) = Unit

        override fun stop() = Unit
    }

    private object NoNetwork : Network {
        override val connection = MutableStateFlow(Connection.NONE)
    }

    /** What plays is always moving: the app is never still, and its time goes on here. */
    private fun SkikoComposeUiTest.until(what: String, ready: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!ready()) {
            check(System.nanoTime() < end) { "Not there: $what" }
            Thread.sleep(5)
            mainClock.advanceTimeByFrame()
        }
    }

    /** What slides has arrived. */
    private fun SkikoComposeUiTest.settle() {
        repeat(60) {
            Thread.sleep(5)
            mainClock.advanceTimeByFrame()
        }
    }

    private fun SkikoComposeUiTest.see(text: String) =
        until(text) {
            onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

    private fun SkikoComposeUiTest.touch(text: String) {
        see(text)
        onAllNodes(hasText(text, substring = true)).onFirst().performClick()
        settle()
    }

    private fun SkikoComposeUiTest.press(name: String) =
        until(name) {
                onAllNodes(named(name)).fetchSemanticsNodes().isNotEmpty()
            }
            .also { onAllNodes(named(name)).onFirst().performClick() }
            .also { settle() }

    private fun named(name: String) = hasText(name) or hasContentDescription(name) or hasClick(name)

    private fun hasClick(label: String) =
        SemanticsMatcher(label) { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    /** Enough of it to be a cover: the app itself has no colours. */
    private fun SkikoComposeUiTest.seeCover(color: Color) =
        until("the cover") {
            val seen = captureToImage().toPixelMap()
            var found = 0
            for (y in 0..<seen.height step 4) for (x in 0..<seen.width step 4) {
                val at = seen[x, y]
                val far = abs(at.red - color.red) + abs(at.green - color.green)
                if (far + abs(at.blue - color.blue) < 0.05f) found++
            }
            found > 1_000
        }

    private val base = createTempDirectory("vehicoule-screens").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = run {
        val covers = File(base, "covers")
        val device =
            Device(
                OkHttp(),
                NoNetwork,
                DiskFolders(covers),
                DiskFiles(File(base, "downloads")),
                Silence,
                DiskFiles(File(base, "backups")),
                covers = DiskFiles(covers),
            )
        localEngine(File(base, "data"), device, scope)
    }
    private val language = Locale.getDefault()

    @BeforeTest
    fun start() {
        Locale.setDefault(Locale.ENGLISH)
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val music = File(base, "music").apply { mkdirs() }
        for ((i, album) in listOf("Low Tide" to "Ana", "Zero Hour" to "Olof").withIndex()) {
            val cover = makeImageBytes(900, 900, EncodedImageFormat.PNG, COLORS[i].toArgb())
            for (number in 1..6) song(music, album.first, album.second, number, cover)
        }
        runBlocking { engine.library.addFolder(music.path, "Music") }
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        Dispatchers.resetMain()
        Locale.setDefault(language)
        base.deleteRecursively()
    }

    private fun on(
        width: Float,
        height: Float,
        bar: Dp,
        pick: Pickers = Pickers({ null }, { null }),
        test: SkikoComposeUiTest.() -> Unit,
    ) {
        runSkikoComposeUiTest(Size(width, height), Density(2f), testTimeout = 1.minutes) {
            mainClock.autoAdvance = false
            val pictures = picturesOf(engine, File(base, "pictures"))
            setContent { App(engine, pictures, pick, emptyMap(), bar = bar) }
            test()
        }
    }

    @Test
    fun `on a phone, from a folder to the player`() =
        on(824f, 1830f, 0.dp) {
            see("Low Tide")
            press("Library")
            seeCover(COLORS[0])
            seeCover(COLORS[1])
            press("Artists")
            touch("Ana")
            see("Song 3 by Ana")
            press("Back")
            press("Albums")
            touch("Low Tide")
            touch("Song 2 by Ana")
            until("playing") { engine.player.state.value.current?.item?.title == "Song 2 by Ana" }
            assertEquals(6, engine.player.queue.value.entries.size)
            press("Open the player")
            see("Up next")
            seeCover(COLORS[0])
        }

    @Test
    fun `in a window, an album is pinned beside its page`() =
        on(2400f, 1500f, 52.dp) {
            press("Library")
            touch("Zero Hour")
            see("Song 1 by Olof")
            seeCover(COLORS[1])
            press("Pin")
            until("the pin") {
                runBlocking { engine.library.pins(Universe.MUSIC).first() }.size == 1
            }
        }

    @Test
    fun `the theme and the language change at once, and their page stays`() =
        on(824f, 1830f, 0.dp) {
            press("Settings")
            touch("Appearance")
            touch("Dark")
            until("the theme") { engine.settings.values.value.theme == Theme.DARK }
            touch("Français")
            see("Langue de l’appareil")
            press("Retour")
            see("Thème sombre, Français")
            press("Retour")
        }

    @Test
    fun `the licence of each part is read in the app`() =
        on(824f, 1830f, 0.dp) {
            press("Settings")
            touch("About")
            see("Vehicoule 0.1")
            touch("Licences")
            touch("AndroidX")
            see("Version 2.0, January 2004")
            press("Back")
            touch("Bricolage Grotesque")
            see("SIL OPEN FONT LICENSE")
        }

    @Test
    fun `a folder is removed from the sources, and its songs go`() =
        on(824f, 1830f, 0.dp) {
            press("Settings")
            touch("Sources")
            see("12 tracks")
            touch("Music")
            touch("Remove this folder")
            until("no folder") { engine.library.folders.value.isEmpty() }
        }

    @Test
    fun `a backup is made, shown before it is restored, and brings a playlist back`() {
        var kept: ByteArray? = null
        val pick =
            Pickers(
                { null },
                { null },
                saveFile = { _, bytes ->
                    kept = bytes
                    true
                },
                backupFile = { kept },
            )
        val list = runBlocking {
            engine.library.createList(Universe.MUSIC, "Sunday", emptyList()) as Answer.Ok
        }
        on(824f, 1830f, 0.dp, pick) {
            press("Settings")
            touch("Backup")
            see("Never")
            touch("Back up now")
            until("the file") { kept != null }
            see("Today")
            val _ = runBlocking { engine.library.deleteList(list.value) }
            touch("From a file")
            see("1 playlist")
            // The row of the page has the same word, under the sheet.
            onAllNodes(hasText("Restore")).onLast().performClick()
            until("the playlist") {
                runBlocking { engine.library.lists(Universe.MUSIC).first() }
                    .any { it.title == "Sunday" }
            }
        }
    }

    @Test
    fun `of two links, each has its own sheet, and a button only does its own`() {
        val incoming = IncomingInbox()
        val links =
            listOf("Sunday", "Monday").map { name ->
                runBlocking {
                    val song = engine.library.search("Song 1 by Ana", Universe.MUSIC).first()
                    val list = engine.library.createList(Universe.MUSIC, name, listOf(song))
                    val shared = engine.library.shareList((list as Answer.Ok).value)
                    ((shared as Answer.Ok).value as Shared.Link).url
                }
            }
        on(824f, 1830f, 0.dp, Pickers({ null }, { null }, incoming = incoming)) {
            incoming.offer(Incoming.Link(links[0]))
            see("Sunday")
            incoming.offer(Incoming.Link(links[1]))
            settle()
            touch("Add to my playlists")
            see("Monday")
            settle()
            // The page under the sheet has one too.
            onAllNodes(hasText("Play")).onLast().performClick()
            until("playing") { engine.player.state.value.current != null }
            settle()
            val names = runBlocking { engine.library.lists(Universe.MUSIC).first() }
            assertEquals(listOf("Monday", "Sunday", "Sunday"), names.map { it.title }.sorted())
        }
    }

    @Test
    fun `the first launch takes a folder, fills the app and does not come back`() {
        val music = File(base, "music").path
        runBlocking { engine.library.removeFolder(music) }
        on(824f, 1830f, 0.dp, Pickers({ music to "Music" }, { null })) {
            touch("Choose a folder")
            until("the end of it") { engine.settings.values.value.welcomed }
            press("Library")
            see("Zero Hour")
        }
        runBlocking { engine.library.removeFolder(music) }
        on(824f, 1830f, 0.dp) {
            press("Library")
            see("What you like and keep will be here.")
        }
    }

    private companion object {
        val COLORS = listOf(Color(0xFF8E24AA), Color(0xFF00897B))
    }
}
