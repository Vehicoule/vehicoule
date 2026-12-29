package org.vehicoule.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * The two made-up providers, whose abilities differ on purpose. Later blocks run the same tests on
 * both.
 */
class ProvidersTest {
    @Test
    fun `each has exactly the methods it announces`() = runBlocking {
        val all = "['search','browse','details','radio','open','lyrics']"
        for (name in listOf("north", "south")) {
            val announced = ask(name, "p.manifest.methods.join()")
            assertEquals(
                announced,
                ask(name, "$all.filter(m => typeof p[m] === 'function').join()"),
                name,
            )
        }
        assertEquals("search,radio,open", ask("south", "p.manifest.methods.join()"))
    }

    @Test
    fun `one asks the network, the other does not`() = runBlocking {
        val north =
            ask("north", "(await p.open({ id: 't1' }, host)).files[0].url") {
                """{"files":[{"url":"from $it"}]}"""
            }
        assertEquals("from https://api.north.example/open/t1", north)
        assertEquals(
            "https://south.example/77.mp3",
            ask("south", "(await p.open({ id: '77' }, host)).files[0].url"),
        )
    }

    @Test
    fun `the same song is spelled differently`() = runBlocking {
        assertEquals(
            "Lumière",
            ask("north", "(await p.search({ text: 'lumiere' })).items[0].title"),
        )
        assertEquals(
            "Lumiere",
            ask("south", "(await p.search({ text: 'lumière' })).items[0].title"),
        )
    }

    @Test
    fun `an error is a code`() = runBlocking {
        for (name in listOf("north", "south")) {
            assertEquals(
                "not_found",
                ask(name, "await p.open({ id: 'nothing' }, host).catch(e => e.code)"),
            )
        }
    }

    private suspend fun ask(
        provider: String,
        question: String,
        network: (String) -> String = { error("no network") },
    ): String = withScript {
        function("send") { args -> network(args[0] as String) }
        run<Any?>(checkNotNull(javaClass.getResource("/providers/$provider.js")).readText())
        run<String>(
            "const p = globalThis.__vehicoulePlugin;" +
                "const host = { log() {}, fetch: async url => ({ status: 200, headers: {}, body: await send(url) }) };" +
                question,
        )
    }
}
