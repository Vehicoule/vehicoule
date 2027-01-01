package org.vehicoule.app.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Library
import org.vehicoule.api.PluginProblem
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.app.demo.DemoEngine
import org.vehicoule.app.demo.DemoPlugins
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.not_a_plugin
import org.vehicoule.app.res.not_done
import org.vehicoule.app.res.plugin_installed
import org.vehicoule.app.res.plugin_update_waits
import org.vehicoule.app.res.plugins_up_to_date
import org.vehicoule.app.res.problem_full
import org.vehicoule.app.res.problem_offline

@OptIn(ExperimentalCoroutinesApi::class)
class SourcesTest {
    private val plugins = DemoPlugins(samples = true)
    private val said = mutableListOf<StringResource>()

    private fun TestScope.sources(
        plugins: Plugins = this@SourcesTest.plugins,
        library: Library = DemoEngine().library,
    ) = Sources(plugins, library, this) { said += it }

    @Test
    fun `the catalogues are asked only when it is said so`() = runTest {
        val sources = sources()
        advanceUntilIdle()
        assertEquals(0, plugins.asked)
        assertNull(sources.available)

        sources.look()
        assertTrue(sources.looking)
        advanceUntilIdle()
        assertFalse(sources.looking)
        // The recommended one is first.
        val offered = sources.available!!.newOnes(plugins.installed.value)
        assertEquals(listOf("charts", "waves"), offered.map { it.info.id })
    }

    @Test
    fun `a plugin is installed once however often it is asked, and then no longer offered`() =
        runTest {
            var installs = 0
            val counted =
                object : Plugins by plugins {
                    override suspend fun install(plugin: AvailablePlugin): Answer<Unit> {
                        installs++
                        return plugins.install(plugin)
                    }
                }
            val sources = sources(counted)
            sources.look()
            advanceUntilIdle()
            val waves = sources.available!!.plugins.first { it.info.id == "waves" }
            sources.install(waves)
            sources.install(waves)
            runCurrent()
            assertEquals(setOf("waves"), sources.installing)
            advanceUntilIdle()
            assertEquals(1, installs)
            assertEquals(emptySet(), sources.installing)
            assertEquals(listOf(Res.string.plugin_installed), said)
            val left = sources.available!!.newOnes(plugins.installed.value)
            assertEquals(listOf("charts"), left.map { it.info.id })
        }

    @Test
    fun `an update that needs an approval is not said to be done`() = runTest {
        val sources = sources()
        sources.update()
        advanceUntilIdle()
        assertEquals(listOf(Res.string.plugin_update_waits), said)

        said.clear()
        sources.install(plugins.installed.value.firstNotNullOf { it.update })
        sources.update()
        advanceUntilIdle()
        sources.update()
        advanceUntilIdle()
        assertEquals(Res.string.plugins_up_to_date, said.last())
        assertFalse(sources.updating)
    }

    @Test
    fun `a failed update says why`() = runTest {
        val offline =
            object : Plugins by plugins {
                override suspend fun update() = listOf(PluginProblem("songs", Problem.OFFLINE))
            }
        sources(offline).update()
        advanceUntilIdle()
        assertEquals(listOf(Res.string.problem_offline), said)
    }

    @Test
    fun `a file that is not a plugin is said and offers nothing`() = runTest {
        val sources = sources()
        assertNull(sources.read(ByteArray(0)))
        assertEquals(listOf(Res.string.not_a_plugin), said)
        assertEquals("waves", sources.read(ByteArray(1))?.info?.id)
    }

    @Test
    fun `a wrong address is kept to be corrected, a right one is asked at once`() = runTest {
        val sources = sources()
        sources.addCatalogue("plugins")
        advanceUntilIdle()
        assertEquals("plugins", sources.address)
        assertEquals(listOf(Res.string.not_done), said)
        assertEquals(0, plugins.asked)

        sources.addCatalogue("https://other.example")
        advanceUntilIdle()
        assertEquals("", sources.address)
        assertEquals(1, plugins.asked)
    }

    @Test
    fun `reading the folders again ends, even when it fails`() = runTest {
        val full =
            object : Library by DemoEngine().library {
                override suspend fun scan(): Answer<Unit> {
                    delay(10)
                    return Answer.Failed(Problem.NO_SPACE)
                }
            }
        val sources = sources(library = full)
        sources.scan()
        assertTrue(sources.scanning)
        advanceUntilIdle()
        assertFalse(sources.scanning)
        assertEquals(listOf(Res.string.problem_full), said)
    }

    @Test
    fun `a plugin only goes back to the version that was shown`() = runTest {
        val sources = sources()
        val before = plugins.installed.value.first { it.previous != null }
        val id = before.info.id
        fun version() = plugins.installed.value.first { it.info.id == id }.info.version
        sources.goBack(id, before.previous!! + 1)
        advanceUntilIdle()
        assertEquals(before.info.version, version())
        assertEquals(listOf(Res.string.not_done), said)
        sources.goBack(id, before.previous!!)
        advanceUntilIdle()
        assertEquals(before.previous, version())
    }

    @Test
    fun `the first launch ends once one source is there, and not when none is`() = runTest {
        var full = true
        val offered = plugins.available().plugins
        val some =
            object : Plugins by plugins {
                override suspend fun install(plugin: AvailablePlugin): Answer<Unit> =
                    if (full || plugin == offered.last()) Answer.Failed(Problem.NO_SPACE)
                    else plugins.install(plugin)
            }
        val sources = sources(some)
        var done = 0
        sources.install(offered) { done++ }
        assertEquals(offered.mapTo(HashSet()) { it.info.id }, sources.installing)
        advanceUntilIdle()
        assertEquals(0, done)
        full = false
        sources.install(offered) { done++ }
        advanceUntilIdle()
        assertEquals(1, done)
        assertEquals(emptySet(), sources.installing)
        // What is missing is said both times.
        assertEquals(listOf(Res.string.problem_full, Res.string.problem_full), said)
    }
}
