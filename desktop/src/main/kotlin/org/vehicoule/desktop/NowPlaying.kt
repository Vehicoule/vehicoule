package org.vehicoule.desktop

import dev.nucleusframework.media.control.MediaControlEvent
import dev.nucleusframework.media.control.MediaControlService
import dev.nucleusframework.media.control.MediaMetadata
import dev.nucleusframework.media.control.MediaPlaybackState
import dev.nucleusframework.media.control.MediaPlaybackStatus
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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

    /** Nothing is heard nor shown any more. */
    fun close()
}

internal object MacCard : SystemCard {
    override fun listen(pressed: (MediaControlEvent) -> Unit) = MediaControlService.attach(pressed)

    override fun show(song: MediaMetadata) = MediaControlService.setMetadata(song)

    override fun move(to: MediaPlaybackState) = MediaControlService.setPlaybackState(to)

    override fun clear() {
        show(MediaMetadata())
        move(MediaPlaybackState(MediaPlaybackStatus.STOPPED))
    }

    override fun close() = MediaControlService.detach()
}

/**
 * Keeps the [card] of the computer like the [player]. The [cover] goes through a file of [folder],
 * which is for that alone.
 */
internal class NowPlaying(
    private val player: Player,
    private val cover: suspend (address: String) -> Answer<ByteArray>,
    private val folder: File,
    private val card: SystemCard,
) {
    /** The picture of [address], in a [file] of its own. */
    private data class Ready(val address: String, val file: File)

    private val ready = MutableStateFlow<Ready?>(null)
    private var shown: MediaMetadata? = null
    private var covers = 0

    suspend fun run() {
        withContext(Dispatchers.IO) { folder.deleteRecursively() }
        card.listen(::obey)
        try {
            follow()
        } finally {
            if (shown != null) card.clear()
            card.close()
        }
    }

    private suspend fun follow() = coroutineScope {
        launch {
            player.state
                .map { it.current?.item?.cover?.large }
                .distinctUntilChanged()
                .collectLatest { address ->
                    ready.value = null
                    if (address != null) offer(address)
                }
        }
        // One after the other, or an old place could be said after a new one.
        combine(player.state, ready, ::Pair).collectLatest { (state, ready) ->
            show(state, ready)
            // The system counts the seconds by itself, and nothing is heard yet.
            while (state.status == Status.LOADING) {
                delay(1_000)
                move(state)
            }
        }
    }

    private fun show(state: PlayerState, ready: Ready?) {
        val item = state.current?.item
        if (item == null) {
            if (shown != null) card.clear()
            shown = null
            return
        }
        // The card never waits for a picture, nor keeps that of another song.
        val picture = ready?.takeIf { it.address == item.cover?.large }?.file?.toURI()
        val song =
            MediaMetadata(
                title = item.title,
                artist = item.creators.joinToString(", ") { it.name }.ifEmpty { null },
                album = item.parent?.title,
                coverUrl = picture?.toString(),
                duration = state.durationMs ?: item.durationMs,
            )
        if (song != shown) card.show(song)
        shown = song
        move(state)
    }

    private fun move(state: PlayerState) {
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

    /**
     * Until another one is wanted. The system opens it when it can: a name used twice could give it
     * the picture of another song.
     */
    private suspend fun offer(address: String) {
        val file = File(folder, "${covers++}")
        try {
            if (!read(address, file)) return
            ready.value = Ready(address, file)
            awaitCancellation()
        } finally {
            file.delete()
        }
    }

    private suspend fun read(address: String, to: File): Boolean {
        val bytes = (cover(address) as? Answer.Ok)?.value ?: return false
        return withContext(Dispatchers.IO) {
            if (tooLarge(bytes)) return@withContext false
            try {
                folder.mkdirs()
                to.writeBytes(bytes)
                true
            } catch (_: IOException) {
                false
            }
        }
    }
}
