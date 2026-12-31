package org.vehicoule.engine.online

import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Match
import org.vehicoule.engine.compare
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.known
import org.vehicoule.engine.plugins.FoundLyrics
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.unlessFull

private const val SameTimesMs = 2_000L

/** The lyrics of a track, kept with it once it is in the library. */
internal class SongLyrics(
    private val database: Database,
    private val plugins: LocalPlugins,
    private val runner: PluginRunner,
    private val now: () -> Long,
) {
    /** As they are kept: read again each time, so that better reading helps old ones too. */
    private class Text(
        val synced: String? = null,
        val plain: String? = null,
        val instrumental: Boolean = false,
    ) {
        fun read(): Lyrics? =
            synced?.let(::parseLrc)
                ?: plain?.let { Lyrics.Plain(it) }
                ?: Lyrics.Instrumental.takeIf { instrumental }
    }

    suspend fun of(item: Item, background: Boolean = false): Answer<Lyrics> =
        withContext(Dispatchers.Default) {
            val notFound = Answer.Failed(Problem.NOT_FOUND)
            if (item.kind != Kind.TRACK) return@withContext notFound
            val (kept, wanted) =
                database.use {
                    val id = known(item)
                    id?.let { kept(it) } to (id?.let { items(listOf(it)).singleOrNull() } ?: item)
                }
            if (kept != null) return@withContext kept.read()?.let { Answer.Ok(it) } ?: notFound

            val asked = plugins.able(item.universe, Ability.LYRICS)
            var best: Text? = null
            var problem: Problem? = null
            for (plugin in asked) {
                val answer =
                    runner.whileCurrent(plugin) { runner.lyrics(plugin, wanted, background) }
                        ?: continue
                when (answer) {
                    is Answer.Failed ->
                        if (answer.problem != Problem.NOT_FOUND) problem = answer.problem
                    is Answer.Ok -> {
                        val found = choose(wanted, answer.value) ?: continue
                        // The times of a later plugin are worth more than the words of an earlier
                        // one.
                        if (best == null || found.synced != null) best = found
                        if (best.synced != null) break
                    }
                }
            }
            val lyrics = best?.read()
            // After a failure nobody knows yet. After a change of plugins, neither.
            if (asked.isNotEmpty() && (lyrics != null || problem == null))
                unlessFull {
                    database.use {
                        val id = known(item) ?: return@use
                        if (id != wanted.id || !asked.all(runner::current)) return@use
                        val current =
                            plugins.enabled(this).filter {
                                item.universe in it.universes && Ability.LYRICS in it.abilities
                            }
                        if (current.map { it.id } == asked.map { it.id }) write(id, best ?: Text())
                    }
                }
            lyrics?.let { Answer.Ok(it) } ?: Answer.Failed(problem ?: Problem.NOT_FOUND)
        }

    /** Null when the plugins must be asked. */
    private fun Tables.kept(id: ItemId): Text? {
        val row = onlineQueries.lyricsOf(id.value).executeAsOneOrNull() ?: return null
        val text = Text(row.synced, row.plain, row.instrumental != 0L)
        val recent = now() - row.fetched_at_ms in 0 until NotFoundMs
        return text.takeIf { recent || it.synced != null || it.plain != null || it.instrumental }
    }

    private fun Tables.write(id: ItemId, text: Text) {
        val before = kept(id)
        if (before?.synced != null || before?.read() != null && text.synced == null) return
        onlineQueries.putLyrics(
            id.value,
            text.synced,
            text.plain,
            if (text.instrumental) 1L else 0L,
            now(),
        )
    }

    private fun choose(wanted: Item, found: List<FoundLyrics>): Text? {
        fun gap(lyrics: FoundLyrics): Long? =
            wanted.durationMs?.let { length -> lyrics.durationMs?.let { abs(it - length) } }
        val same = found.filter { isSameSong(wanted, it) }
        return same
            .filter { lyrics ->
                gap(lyrics).let { it != null && it <= SameTimesMs } &&
                    lyrics.synced?.let(::parseLrc) != null
            }
            .minByOrNull { gap(it) ?: 0 }
            ?.let { Text(synced = it.synced) } ?: same.firstNotNullOfOrNull(::plain)
    }

    /** A doubtful match must not supply lyrics either. */
    private fun isSameSong(wanted: Item, found: FoundLyrics): Boolean {
        val described =
            Item(
                ItemId(""),
                wanted.universe,
                wanted.kind,
                found.title,
                creators = found.creators.map { Creator(it) },
                durationMs = found.durationMs,
                parent = found.album?.let { Parent(it) },
            )
        return compare(wanted, described) == Match.SURE
    }

    private fun plain(found: FoundLyrics): Text? {
        val words =
            found.plain ?: found.synced?.let(::parseLrc)?.lines?.joinToString("\n") { it.text }
        return when {
            words != null -> Text(plain = words)
            found.instrumental -> Text(instrumental = true)
            else -> null
        }
    }
}
