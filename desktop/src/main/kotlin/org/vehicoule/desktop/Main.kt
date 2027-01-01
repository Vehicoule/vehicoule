package org.vehicoule.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import dev.nucleusframework.application.nucleusApplication
import java.io.File
import java.io.IOException
import java.net.URI
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.vehicoule.app.App
import org.vehicoule.app.Incoming
import org.vehicoule.app.IncomingInbox
import org.vehicoule.app.Pickers
import org.vehicoule.app.pictures.coverChecks
import org.vehicoule.app.pictures.picturesOf
import org.vehicoule.app.playerSpeed
import org.vehicoule.app.runChecks
import org.vehicoule.app.shell.onKey
import org.vehicoule.app.shell.rememberPlaces
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.MachineNetwork
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.localEngine
import org.vehicoule.engine.speedChecks

private const val MAX_DESKTOP_LINK_BYTES = 4096 + "vehicoule://open#1".length
private const val MAX_FILE_BYTES = 5 shl 20

/** `--check` runs the device checks without a window, and `--speed` the measures. */
fun main(args: Array<String>) {
    val temporary = File(System.getProperty("java.io.tmpdir"))
    if ("--check" in args)
        answer(deviceChecks(temporary) + desktopChecks(temporary) + coverChecks())
    val home = File(System.getProperty("user.home"))
    val folder = File(home, "Library/Application Support/Vehicoule")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val device =
        Device(
            OkHttp(),
            MachineNetwork(scope),
            DiskFolders(File(folder, "covers")),
            DiskFiles(File(folder, "downloads")),
            MpvSound(scope),
            DiskFiles(File(folder, "backups")),
            DiskFiles(File(folder, "covers")),
        )
    val engine = localEngine(folder, device, scope)
    if ("--speed" in args)
        answer(mapOf("Player" to suspend { playerSpeed(engine) }) + speedChecks(temporary))
    val pictures = picturesOf(engine, File(home, "Library/Caches/Vehicoule/covers"))
    val incoming = IncomingInbox()
    nucleusApplication(args) {
        // Nucleus buffers cold-start macOS openURLs events in TaoDeepLinkBridge until setSink runs.
        DisposableEffect(incoming) {
            var opening: Job? = null
            onDeepLink { uri ->
                // The last thing opened wins, even over a file that is slow to read.
                opening?.cancel()
                opening = scope.launch { readDesktopUri(uri)?.let(incoming::offer) }
            }
            onDispose {}
        }
        // Not before: a second app that is opened has ended by now, and the keys have a thread.
        LaunchedEffect(engine) {
            val covers = File(temporary, "vehicoule-now-playing")
            val card = NowPlaying(engine.player, engine.library::cover, covers, MacCard)
            withContext(Dispatchers.Default) { card.run() }
        }
        val places = rememberPlaces(engine.library)
        val close = {
            runBlocking { engine.flush() }
            exitApplication()
        }
        AppWindow(close, onKey = places::onKey) { bar ->
            App(
                engine,
                pictures,
                Pickers(
                    folder = ::pickFolder,
                    file = ::pickFile,
                    shareLink = ::copyLink,
                    shareFile = ::shareFile,
                    saveFile = ::saveFile,
                    incoming = incoming,
                ),
                bar = bar,
                places = places,
            )
        }
    }
}

private fun answer(asked: Map<String, suspend () -> String>): Nothing {
    val passed = runBlocking { runChecks(asked) { name, result -> println("$name: $result") } }
    exitProcess(if (passed) 0 else 1)
}

/** What the Mac asks the app to open: a link, or a `.vehicoule` file from the Finder. */
internal suspend fun readDesktopUri(uri: URI, maxBytes: Int = MAX_FILE_BYTES): Incoming? {
    if (!uri.scheme.equals("file", ignoreCase = true)) return classifyDesktopUri(uri)
    if (!uri.path.orEmpty().endsWith(".vehicoule", ignoreCase = true)) return null
    return withContext(Dispatchers.IO) {
        try {
            val bytes = File(uri).inputStream().use { it.readNBytes(maxBytes + 1) }
            if (bytes.size > maxBytes) Incoming.Failed("File too large") else Incoming.File(bytes)
        } catch (_: IOException) {
            Incoming.Failed("Could not read file")
        } catch (_: IllegalArgumentException) {
            Incoming.Failed("Invalid file address")
        }
    }
}

internal fun classifyDesktopUri(uri: URI, maxBytes: Int = MAX_DESKTOP_LINK_BYTES): Incoming? {
    if (!uri.scheme.equals("vehicoule", ignoreCase = true)) return null
    if (!uri.host.equals("open", ignoreCase = true)) return null
    val raw = uri.toString()
    if (raw.length > maxBytes || raw.toByteArray(Charsets.UTF_8).size > maxBytes) {
        return Incoming.Failed("Link too long")
    }
    return Incoming.Link(raw)
}

internal fun safeMacFileName(raw: String): String =
    raw.substringAfterLast('/')
        .substringAfterLast('\\')
        .filter { it >= ' ' && it != ':' }
        .trim()
        .trimStart('.')
        .take(80)
        .trimEnd()
        .ifEmpty { "vehicoule-file" }

private suspend fun pickFolder() = choose("folder")?.let { it.path to it.name }

private suspend fun pickFile(): ByteArray? {
    val file = choose("file") ?: return null
    return withContext(Dispatchers.IO) {
        try {
            file.takeIf { it.isFile && it.length() <= (200L shl 20) }?.readBytes()
        } catch (_: IOException) {
            null
        }
    }
}

private suspend fun copyLink(url: String): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("pbcopy").start()
            process.outputStream.use { it.write(url.toByteArray(Charsets.UTF_8)) }
            process.waitFor() == 0
        } catch (_: IOException) {
            // Clipboard helper unavailable in headless environments.
            false
        }
    }

private suspend fun shareFile(name: String, bytes: ByteArray) {
    if (!saveFile(name, bytes)) return
}

private suspend fun saveFile(name: String, bytes: ByteArray): Boolean =
    withContext(Dispatchers.IO) {
        val safe = safeMacFileName(name)
        val process =
            ProcessBuilder(
                    "osascript",
                    "-e",
                    "on run argv",
                    "-e",
                    "POSIX path of (choose file name default name (item 1 of argv))",
                    "-e",
                    "end run",
                    "--",
                    safe,
                )
                .start()
        val path = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() != 0 || path.isEmpty()) return@withContext false
        try {
            File(path).writeBytes(bytes)
            true
        } catch (_: IOException) {
            false
        }
    }

/** The Mac's own window, through its script language: enough for a test page. */
private suspend fun choose(what: String): File? =
    withContext(Dispatchers.IO) {
        ProcessBuilder("osascript", "-e", "POSIX path of (choose $what)")
            .start()
            .inputStream
            .bufferedReader()
            .readText()
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let(::File)
    }
