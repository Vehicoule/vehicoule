package org.vehicoule.app.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.vehicoule.api.Answer
import org.vehicoule.api.Available
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Library
import org.vehicoule.api.Plugins
import org.vehicoule.api.Problem
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.not_a_plugin
import org.vehicoule.app.res.not_done
import org.vehicoule.app.res.plugin_installed
import org.vehicoule.app.res.plugin_update_waits
import org.vehicoule.app.res.plugins_up_to_date
import org.vehicoule.app.res.problem_full
import org.vehicoule.app.res.problem_offline

/** What is under way with the plugins and the folders. It goes on when its page is left. */
@Stable
internal class Sources(
    private val plugins: Plugins,
    private val library: Library,
    private val scope: CoroutineScope,
    private val say: suspend (StringResource) -> Unit,
) {
    /** What the catalogues offer. Null until they were asked. */
    var available by mutableStateOf<Available?>(null)
        private set

    var looking by mutableStateOf(false)
        private set

    var updating by mutableStateOf(false)
        private set

    var scanning by mutableStateOf(false)
        private set

    /** Those being installed, by their identifier. */
    var installing by mutableStateOf(emptySet<String>())
        private set

    /** What was typed last, so that a mistake is corrected and not typed again. */
    var address by mutableStateOf("")
        private set

    private var look: Job? = null

    /** Asks the catalogues. Nothing else does, and so nothing reaches the network before. */
    fun look() {
        look?.cancel()
        looking = true
        look = scope.launch {
            available = plugins.available()
            looking = false
        }
    }

    fun update() {
        if (updating) return
        updating = true
        scope.launch {
            val problems = plugins.update()
            val waits = plugins.installed.first().any { it.update != null }
            updating = false
            say(
                when {
                    problems.isNotEmpty() -> wordsOf(problems.first().problem)
                    waits -> Res.string.plugin_update_waits
                    else -> Res.string.plugins_up_to_date
                },
            )
        }
    }

    fun install(plugin: AvailablePlugin) {
        val id = plugin.info.id
        if (id in installing) return
        installing += id
        scope.launch {
            val done = plugins.install(plugin)
            installing -= id
            say(if (done is Answer.Failed) wordsOf(done.problem) else Res.string.plugin_installed)
        }
    }

    /** All of them, then [onDone] unless none could be. */
    fun install(chosen: List<AvailablePlugin>, onDone: () -> Unit) {
        if (chosen.isEmpty() || installing.isNotEmpty()) return
        installing = chosen.mapTo(HashSet()) { it.info.id }
        scope.launch {
            val failed = chosen.mapNotNull { plugins.install(it) as? Answer.Failed }
            installing = emptySet()
            if (failed.size < chosen.size) onDone()
            if (failed.isNotEmpty()) say(wordsOf(failed.first().problem))
        }
    }

    /** A file is read before anything is asked: null when it is not a plugin. */
    suspend fun read(file: ByteArray): AvailablePlugin? =
        when (val read = plugins.read(file)) {
            is Answer.Ok -> read.value
            is Answer.Failed -> null.also { say(Res.string.not_a_plugin) }
        }

    fun addCatalogue(typed: String) {
        address = typed
        scope.launch {
            when (val added = plugins.addCatalogue(typed)) {
                is Answer.Failed -> say(wordsOf(added.problem))
                is Answer.Ok -> {
                    address = ""
                    look()
                }
            }
        }
    }

    fun removeCatalogue(url: String) = ask(::look) { plugins.removeCatalogue(url) }

    fun enable(id: String, on: Boolean) = ask { plugins.enable(id, on) }

    /** To the [version] that was shown. An update may have come meanwhile, and changed it. */
    fun goBack(id: String, version: Int) = ask {
        val there = plugins.installed.value.find { it.info.id == id }
        if (there?.previous == version) plugins.goBack(id) else Answer.Failed(Problem.UNAVAILABLE)
    }

    fun remove(id: String) = ask { plugins.remove(id) }

    fun order(ids: List<String>, onWritten: () -> Unit) = scope.launch {
        val done = plugins.order(ids)
        onWritten()
        if (done is Answer.Failed) say(wordsOf(done.problem))
    }

    fun scan() {
        if (scanning) return
        scanning = true
        ask({ scanning = false }, { scanning = false }) { library.scan() }
    }

    /** [onPicked] comes before the folder is read, which can take minutes. */
    fun addFolder(pick: suspend () -> Pair<String, String>?, onPicked: () -> Unit = {}) {
        scope.launch {
            val (location, name) = pick() ?: return@launch
            onPicked()
            val done = library.addFolder(location, name)
            if (done is Answer.Failed) say(wordsOf(done.problem))
        }
    }

    fun removeFolder(location: String) = ask { library.removeFolder(location) }

    private fun ask(
        onDone: () -> Unit = {},
        onFailed: () -> Unit = {},
        what: suspend () -> Answer<*>,
    ) {
        scope.launch {
            val done = what()
            if (done is Answer.Failed) {
                onFailed()
                say(wordsOf(done.problem))
            } else onDone()
        }
    }
}

/** Why something asked for was not done. */
internal fun wordsOf(problem: Problem) =
    when (problem) {
        Problem.OFFLINE -> Res.string.problem_offline
        Problem.NO_SPACE -> Res.string.problem_full
        else -> Res.string.not_done
    }
