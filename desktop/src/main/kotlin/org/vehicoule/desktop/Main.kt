package org.vehicoule.desktop

import dev.nucleusframework.application.Window
import dev.nucleusframework.application.nucleusApplication
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.vehicoule.app.Pickers
import org.vehicoule.app.TestPage
import org.vehicoule.app.runChecks
import org.vehicoule.engine.Device
import org.vehicoule.engine.DiskFiles
import org.vehicoule.engine.MachineNetwork
import org.vehicoule.engine.OkHttp
import org.vehicoule.engine.deviceChecks
import org.vehicoule.engine.localEngine

/** `--check` runs the device checks without a window. */
fun main(args: Array<String>) {
    val temporary = File(System.getProperty("java.io.tmpdir"))
    val checks = deviceChecks(temporary) + desktopChecks(temporary)
    if ("--check" in args) {
        val passed = runBlocking { runChecks(checks) { name, result -> println("$name: $result") } }
        exitProcess(if (passed) 0 else 1)
    }
    val folder = File(System.getProperty("user.home"), "Library/Application Support/Vehicoule")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val device =
        Device(
            OkHttp(),
            MachineNetwork(scope),
            DiskFolders(File(folder, "covers")),
            DiskFiles(File(folder, "downloads")),
            MpvSound(scope),
        )
    val engine = localEngine(folder, device, scope)
    nucleusApplication(args) {
        Window(
            onCloseRequest = {
                runBlocking { engine.flush() }
                exitApplication()
            },
            title = "Vehicoule",
        ) {
            TestPage(engine, Pickers(::pickFolder, ::pickFile), checks)
        }
    }
}

private suspend fun pickFolder() = choose("folder")?.let { it.path to it.name }

private suspend fun pickFile() = choose("file")?.readBytes()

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
