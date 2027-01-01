package org.vehicoule.desktop

import dev.nucleusframework.media.control.MediaControlService
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.vehicoule.engine.FoundFile
import org.vehicoule.engine.Media
import org.vehicoule.engine.SoundEvent

/** The libraries that the native app must allow by name: a test on a JVM cannot show it. */
internal fun desktopChecks(folder: File): Map<String, suspend () -> String> =
    mapOf(
        "Tags" to
            {
                withSong(folder) { song ->
                    val file = FoundFile(song.path, song.name, folder.path, song.length(), 0)
                    val tags = DiskFolders(folder).tags(file)
                    check(tags.title == TITLE && tags.artist == "Someone") { "read $tags" }
                    "title and artist read"
                }
            },
        "Now playing" to
            {
                check(MediaControlService.isAvailable()) { "its library is missing" }
                // No more: on the test page, the app is using it.
                "its library is there"
            },
        "Sound" to
            {
                withSong(folder) { song ->
                    val sound = MpvSound(CoroutineScope(Dispatchers.Default), audioOutput = "null")
                    sound.use {
                        coroutineScope {
                            val playing =
                                async(start = CoroutineStart.UNDISPATCHED) {
                                    sound.events.first { it is SoundEvent.Moved && it.playing }
                                }
                            val start = TimeSource.Monotonic.markNow()
                            sound.load(1, Media(song.path), startMs = 0, play = true)
                            withTimeout(5_000) { playing.await() }
                            "playing after ${start.elapsedNow().inWholeMilliseconds} ms"
                        }
                    }
                }
            },
    )

private const val TITLE = "Élégie"

/** Three seconds of silence, with a title and an artist. */
private suspend fun withSong(folder: File, block: suspend (File) -> String): String {
    val file = File.createTempFile("check", ".mp3", folder)
    try {
        file.writeBytes(song())
        return block(file)
    } finally {
        file.delete()
    }
}

private fun song(): ByteArray {
    val frames = ByteArrayOutputStream()
    for ((id, text) in listOf("TIT2" to TITLE, "TPE1" to "Someone")) {
        val body = byteArrayOf(0) + text.toByteArray(Charsets.ISO_8859_1)
        frames.write(id.toByteArray())
        frames.write(byteArrayOf(0, 0, 0, body.size.toByte(), 0, 0))
        frames.write(body)
    }
    val out = ByteArrayOutputStream()
    out.write("ID3".toByteArray())
    out.write(byteArrayOf(3, 0, 0, 0, 0, 0, frames.size().toByte()))
    frames.writeTo(out)
    // MPEG 1 layer 3, 128 kbit/s, 44.1 kHz: a frame of zeros is silence.
    val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0) + ByteArray(413)
    repeat(115) { out.write(frame) }
    return out.toByteArray()
}
