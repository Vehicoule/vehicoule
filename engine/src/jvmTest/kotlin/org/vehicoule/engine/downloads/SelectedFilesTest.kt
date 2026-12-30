package org.vehicoule.engine.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Kind
import org.vehicoule.api.Problem

class SelectedFilesTest {
    private val sound = listOf(Asset("low", bitrate = 64), Asset("high", bitrate = 192))
    private val picture =
        listOf(
            Asset("sd", "video", "video/mp4", 700, 480),
            Asset("hd", "video", "video/mp4", 1600, 1080),
        )
    private val movies =
        listOf(
            Asset("small", "media", "video/mp4", 500, 360),
            Asset("big", "media", "video/mp4", 1200, 720),
        )
    private val text =
        listOf(Asset("first", "subtitle", "text/vtt"), Asset("second", "subtitle", "text/vtt"))
    private val pages = listOf(Asset("one", "page", "image/png"), Asset("two", "page", "image/png"))

    @Test
    fun `music chooses the best audio even when a movie has more bits`() =
        select(Kind.TRACK, movies + sound, "high")

    @Test
    fun `a book takes every document ahead of pages`() =
        select(
            Kind.BOOK,
            pages +
                listOf(
                    Asset("paper", "document", "application/pdf"),
                    Asset("ink", "document", "application/epub+zip"),
                ),
            "paper",
            "ink",
        )

    @Test
    fun `a comic without a document takes all pages`() = select(Kind.BOOK, pages, "one", "two")

    @Test
    fun `a film prefers combined media and keeps all subtitles`() =
        select(Kind.FILM, sound + movies + picture + text, "big", "first", "second")

    @Test
    fun `a split film keeps the best video and audio and all subtitles`() =
        select(Kind.FILM, picture + sound + text, "hd", "high", "first", "second")

    private fun select(kind: Kind, assets: List<Asset>, vararg keys: String) = downloadsTest {
        val work = item("harbour", kind)
        server.assets = { assets }
        downloads.start(work)
        done(work.id)
        assertEquals(keys.sorted(), server.calls.map { it.key }.sorted())
        contents(keys.map { original(it) })
        downloads.remove(setOf(work.id))
        gone(setOf(work.id))
        storage(0)
        assertTrue(disk.list().isEmpty())
    }

    @Test
    fun `the mime alone rules out segmented streams`() {
        for (mime in
            listOf(
                "application/vnd.apple.mpegurl",
                "application/x-mpegURL",
                "application/dash+xml",
            )) downloadsTest {
            val film = item("plain", Kind.FILM)
            server.assets = { listOf(Asset(it, "media", mime)) }
            downloads.start(film)
            assertEquals(Problem.UNAVAILABLE, status(film.id, DownloadStatus.FAILED).problem)
            assertTrue(server.calls.isEmpty())
            assertTrue(disk.list().isEmpty())
        }
    }
}
