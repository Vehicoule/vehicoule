package org.vehicoule.desktop

import dev.nucleusframework.media.control.MediaControlEvent
import dev.nucleusframework.media.control.MediaControlService
import dev.nucleusframework.media.control.MediaMetadata
import dev.nucleusframework.media.control.MediaPlaybackState
import dev.nucleusframework.media.control.MediaPlaybackStatus
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vehicoule.api.Answer
import org.vehicoule.api.Player
import org.vehicoule.api.PlayerState
import org.vehicoule.api.Status
import org.vehicoule.app.pictures.tooLarge

/** What the computer shows of what plays, wherever it does. */
internal interface SystemCard {
    /** Its buttons, the media keys and those of the headphones. */
    fun listen(pressed: (MediaControlEvent) -> Unit)

    /** Forgets the place in the song: [move] has to follow. */
    fun show(song: MediaMetadata)

    fun move(to: MediaPlaybackState)

    fun clear()
}

internal object MacCard : SystemCard {
    override fun listen(pressed: (MediaControlEvent) -> Unit) = MediaControlService.attach(pressed)

    override fun show(song: MediaMetadata) = MediaControlService.setMetadata(song)

    override fun move(to: MediaPlaybackState) = MediaControlService.setPlaybackState(to)

    override fun clear() {
        show(MediaMetadata())
        move(MediaPlaybackState(MediaPlaybackStatus.STOPPED))
    }
}

/**
 * Keeps the [card] of the computer like the [player]. The [cover] goes through a file of [folder].
 */
internal class NowPlaying(
    private val player: Player,
    private val cover: suspend (address: String) -> Answer<ByteArray>,
    private val folder: File,
    private val card: SystemCard,
) {
    private val file = File(folder, "vehicoule-now-playing")

    /** The address of the picture that is in [file]. */
    private var shown: String? = null

    suspend fun run() = coroutineScope {
        card.listen(::obey)
        launch {
            player.state
                .distinctUntilChangedBy { Triple(it.status, it.clock, it.current == null) }
                .collect { move() }
        }
        player.state
            .map { state -> state.song() to state.current?.item?.cover?.large }
            .distinctUntilChanged()
            .collectLatest { (song, address) ->
                // The card never waits for a picture, nor keeps that of another song.
                if (address != shown) {
                    shown = null
                    show(song)
                    if (address != null && read(address)) shown = address
                }
                // The length is often known after the rest.
                show(if (shown == null) song else song?.copy(coverUrl = "${file.toURI()}"))
            }
    }

    private fun show(song: MediaMetadata?) {
        if (song == null) return card.clear()
        card.show(song)
        move()
    }

    private fun move() {
        val state = player.state.value
        if (state.current == null) return
        val status =
            when (state.status) {
                // While it loads, the button that makes sense is pause.
                Status.LOADING,
                Status.PLAYING -> MediaPlaybackStatus.PLAYING
                Status.PAUSED,
                Status.ENDED -> MediaPlaybackStatus.PAUSED
                Status.STOPPED -> MediaPlaybackStatus.STOPPED
            }
        card.move(MediaPlaybackState(status, state.clock.now()))
    }

    private fun obey(event: MediaControlEvent) {
        when (event) {
            MediaControlEvent.Play -> player.resume()
            MediaControlEvent.Pause -> player.pause()
            MediaControlEvent.Toggle ->
                when (player.state.value.status) {
                    Status.LOADING,
                    Status.PLAYING -> player.pause()
                    else -> player.resume()
                }
            MediaControlEvent.Next -> player.next()
            MediaControlEvent.Previous -> player.previous()
            MediaControlEvent.Stop -> player.stop()
            is MediaControlEvent.SetPosition -> player.seek(event.positionMs.coerceAtLeast(0))
            else -> Unit
        }
    }

    private suspend fun read(address: String): Boolean {
        val bytes = (cover(address) as? Answer.Ok)?.value ?: return false
        return withContext(Dispatchers.IO) {
            if (tooLarge(bytes)) return@withContext false
            try {
                // The system may still be reading the one before: it is replaced, not changed.
                val part = File.createTempFile("vehicoule", ".part", folder)
                part.writeBytes(bytes)
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: IOException) {
                false
            }
        }
    }
}

private fun PlayerState.song(): MediaMetadata? {
    val item = current?.item ?: return null
    return MediaMetadata(
        title = item.title,
        artist = item.creators.joinToString(", ") { it.name }.ifEmpty { null },
        album = item.parent?.title,
        duration = durationMs ?: item.durationMs,
    )
}
