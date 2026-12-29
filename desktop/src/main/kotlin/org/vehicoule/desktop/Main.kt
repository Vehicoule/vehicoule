package org.vehicoule.desktop

import dev.nucleusframework.application.Window
import dev.nucleusframework.application.nucleusApplication
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import org.vehicoule.app.TestPage
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.runChecks
import org.vehicoule.engine.deviceChecks

/** `--check` runs the device checks without a window. */
fun main(args: Array<String>) {
    val checks = deviceChecks(File(System.getProperty("java.io.tmpdir")))
    if ("--check" in args) {
        val passed = runBlocking { runChecks(checks) { name, result -> println("$name: $result") } }
        exitProcess(if (passed) 0 else 1)
    }
    val engine = DemoEngine()
    nucleusApplication(args) {
        Window(onCloseRequest = ::exitApplication, title = "Vehicoule") { TestPage(engine, checks) }
    }
}
