package org.vehicoule.engine.online

import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.vehicoule.api.Ability
import org.vehicoule.api.Answer
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Lyrics
import org.vehicoule.api.LyricsVersion
import org.vehicoule.api.Parent
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Match
import org.vehicoule.engine.compare
import org.vehicoule.engine.db.Tables
import org.vehicoule.engine.items
import org.vehicoule.engine.keep
import org.vehicoule.engine.known
import org.vehicoule.engine.plugins.FoundLyrics
import org.vehicoule.engine.plugins.LocalPlugins
import org.vehicoule.engine.plugins.PluginRunner
import org.vehicoule.engine.unlessFull

private const val SameTimesMs = 2_000L

/** More is another version, not a correction. */
private const val MaxLaterMs = 60_000L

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
        val laterMs: Long = 0,
        /** By the user. */
        val chosen: Boolean = false,
    ) {
        fun read(): Lyrics? =
            synced?.let { parseLrc(it, laterMs) }
                ?: plain?.let { Lyrics.Plain(it) }
                ?: Lyrics.Instrumental.takeIf { instrumental }
    }

    suspend fun of(item: Item, background: Boolean = false): Answer<Lyrics> =
        withContext(Dispatchers.Default) {
            val notFound = Answer.Failed(Problem.NOT_FOUND)
            if (item.kind != Kind.TRACK) return@withContext notFound
            val (kept, wanted) = inLibrary(item)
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

    /** What is kept of its lyrics, and the item as the library describes it. */
    private suspend fun inLibrary(item: Item): Pair<Text?, Item> = database.use {
        val id = known(item)
        id?.let { kept(it) } to (id?.let { items(listOf(it)).singleOrNull() } ?: item)
    }

    suspend fun versions(item: Item): Answer<List<LyricsVersion>> =
        withContext(Dispatchers.Default) {
            if (item.kind != Kind.TRACK) return@withContext Answer.Failed(Problem.NOT_FOUND)
            val (kept, wanted) = inLibrary(item)
            val answers = coroutineScope {
                plugins
                    .able(item.universe, Ability.LYRICS)
                    .map { async { runner.whileCurrent(it) { runner.lyrics(it, wanted, false) } } }
                    .awaitAll()
            }
            val found =
                answers
                    .filterIsInstance<Answer.Ok<List<FoundLyrics>>>()
                    .flatMap { it.value }
                    .sortedWith(
                        // A sort keeps the order of the plugins between equals.
                        compareBy(
                            { !isSameSong(wanted, it) },
                            { gap(wanted, it) ?: Long.MAX_VALUE },
                        ),
                    )
                    .mapNotNull { version(it, kept?.synced ?: kept?.plain) }
                    .distinctBy { it.text }
            val problems = answers.filterIsInstance<Answer.Failed>().map { it.problem }
            if (found.isEmpty()) failure(problems) else Answer.Ok(found)
        }

    private fun version(found: FoundLyrics, current: String?): LyricsVersion? {
        val synced = found.synced?.takeIf { parseLrc(it) != null }
        val text = synced ?: plain(found)?.plain ?: return null
        return LyricsVersion(
            found.title,
            found.creators,
            found.durationMs,
            synced != null,
            text,
            text == current,
        )
    }

    suspend fun choose(item: Item, version: LyricsVersion): Answer<Lyrics> =
        correct(item) {
            if (version.synced) Text(synced = version.text) else Text(plain = version.text)
        }

    suspend fun read(item: Item, file: ByteArray): Answer<Lyrics> =
        correct(item) {
            val text = readText(file) ?: return@correct null
            if (parseLrc(text) != null) Text(synced = text)
            else withoutTags(text).takeIf { it.isNotBlank() }?.let { Text(plain = it) }
        }

    suspend fun move(item: Item, laterMs: Long): Answer<Lyrics> {
        // Only the lyrics of what is in the library are kept: those on screen may not be yet.
        if (item.kind == Kind.TRACK) unlessFull { database.use { keep(item) } }
        val found = of(item)
        if (found is Answer.Failed) return found
        return correct(item) { kept ->
            kept?.synced?.let {
                Text(synced = it, laterMs = laterMs.coerceIn(-MaxLaterMs, MaxLaterMs))
            }
        }
    }

    /** Writes what the user wants in place of what is kept. Null changes nothing. */
    private suspend fun correct(item: Item, change: (Text?) -> Text?): Answer<Lyrics> =
        withContext(Dispatchers.Default) {
            val notFound = Answer.Failed(Problem.NOT_FOUND)
            if (item.kind != Kind.TRACK) return@withContext notFound
            unlessFull {
                database.use {
                    val text = change(known(item)?.let { kept(it) })
                    val lyrics = text?.read() ?: return@use notFound
                    put(keep(item), text, chosen = true)
                    Answer.Ok(lyrics)
                }
            } ?: Answer.Failed(Problem.NO_SPACE)
        }

    /** Null when the plugins must be asked. */
    private fun Tables.kept(id: ItemId): Text? {
        val row = onlineQueries.lyricsOf(id.value).executeAsOneOrNull() ?: return null
        val text =
            Text(row.synced, row.plain, row.instrumental != 0L, row.later_ms, row.chosen != 0L)
        val recent = now() - row.fetched_at_ms in 0 until NotFoundMs
        return text.takeIf { recent || it.synced != null || it.plain != null || it.instrumental }
    }

    private fun Tables.write(id: ItemId, text: Text) {
        val before = kept(id)
        if (before?.chosen == true) return
        if (before?.synced != null || before?.read() != null && text.synced == null) return
        put(id, text, chosen = false)
    }

    private fun Tables.put(id: ItemId, text: Text, chosen: Boolean) {
        val _ =
            onlineQueries.putLyrics(
                id.value,
                text.synced,
                text.plain,
                if (text.instrumental) 1L else 0L,
                now(),
                text.laterMs,
                if (chosen) 1L else 0L,
            )
    }

    private fun gap(wanted: Item, lyrics: FoundLyrics): Long? =
        wanted.durationMs?.let { length -> lyrics.durationMs?.let { abs(it - length) } }

    private fun choose(wanted: Item, found: List<FoundLyrics>): Text? {
        val same = found.filter { isSameSong(wanted, it) }
        return same
            .filter { lyrics ->
                gap(wanted, lyrics).let { it != null && it <= SameTimesMs } &&
                    lyrics.synced?.let(::parseLrc) != null
            }
            .minByOrNull { gap(wanted, it) ?: 0 }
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
            found.plain?.takeIf { it.isNotBlank() }
                ?: found.synced?.let(::parseLrc)?.lines?.joinToString("\n") { it.text }
        return when {
            words != null -> Text(plain = words)
            found.instrumental -> Text(instrumental = true)
            else -> null
        }
    }
}
