package org.vehicoule.api

/**
 * Everything the screens can ask. Three forms, and only three: a flow for what changes, a suspend
 * function for a question, a plain function for a player command. None of them blocks the caller,
 * and none throws: a problem is a value.
 */
interface Engine {
    val library: Library
    val player: Player
    val online: Online
    val downloads: Downloads
    val plugins: Plugins
    val settings: Settings

    /**
     * Returns once what was kept is read: settings, plugins, marks, folders and queue. Before that
     * they are empty, which is not the same as having none. The first screen waits for it.
     */
    suspend fun ready()
}

/** The whole list. The UI writes the words. */
enum class Problem {
    OFFLINE,
    UNAVAILABLE,
    TOO_MANY_REQUESTS,
    NOT_FOUND,
    PLUGIN_FAILED,
    NO_SPACE,
}

sealed interface Answer<out T> {
    data class Ok<out T>(val value: T) : Answer<T>

    data class Failed(val problem: Problem) : Answer<Nothing>
}

/** One plugin that could not answer, while the others did. */
data class PluginProblem(val plugin: String, val problem: Problem)
