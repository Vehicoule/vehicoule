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
import org.vehicoule.api.Engine
import org.vehicoule.app.Pickers
import org.vehicoule.app.TestPage
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.runChecks
import org.vehicoule.engine.Device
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
    val device = Device(OkHttp(), DiskFolders(File(folder, "covers")), MpvSound(scope))
    val local = localEngine(folder, device, scope)
    // What is not built yet still comes from the demo.
    val engine =
        object : Engine by DemoEngine() {
            override val library = local.library
            override val player = local.player
            override val online = local.online
            override val plugins = local.plugins
        }
    nucleusApplication(args) {
        Window(
            onCloseRequest = {
                runBlocking { local.flush() }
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
