package org.vehicoule.engine.online

import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.vehicoule.api.Place
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.plugins.FakeReply

/** Online flows parse and compare off the thread that collects them. */
class OffCollectorThreadTest {
    private val env = OnlineHarness()

    @AfterTest fun clean() = env.close()

    @Test
    fun `search, page, and details run their work off the collecting thread`() = runBlocking {
        val collector = "collector-ui-thread"
        val onCollector = Collections.synchronizedSet(mutableSetOf<Boolean>())
        fun record() {
            onCollector += Thread.currentThread().name.startsWith(collector)
        }
        val albumJson =
            """{"id":"a1","universe":"music","kind":"album","title":"Low Tide","creators":[{"name":"Ana Ferreira"}],"count":1}"""
        env.http.routeMethod("p1", "search") {
            record()
            FakeReply.text(
                """{"items":[{"id":"t1","universe":"music","kind":"track","title":"Harbour Lights","creators":[{"name":"Ana Ferreira"}],"durationMs":200000}]}""",
            )
        }
        env.http.routeMethod("p1", "browse") {
            record()
            FakeReply.text("""{"rows":[{"title":"Home","items":[]}]}""")
        }
        env.http.routeMethod("p1", "details") {
            record()
            FakeReply.text("""{"item":$albumJson,"description":"Details"}""")
        }

        env.run {
            install(bridgePluginJs("p1", methods = listOf("search", "browse", "details")))
            val album = sampleAlbum("Low Tide", count = 1).copy(source = Source("p1", "a1"))
            Executors.newSingleThreadExecutor { Thread(it, collector) }
                .asCoroutineDispatcher()
                .use { ui ->
                    withContext(ui) {
                        searchDone("Harbour")
                        online.page(Place.Home(Universe.MUSIC)).awaitFirst { !it.loading }
                        library.details(album).awaitFirst { !it.loading }
                    }
                }
        }
        assertEquals(setOf(false), onCollector)
    }
}
