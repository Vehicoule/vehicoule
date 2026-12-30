package org.vehicoule.engine.backup

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.vehicoule.api.Answer
import org.vehicoule.api.ItemId
import org.vehicoule.api.Universe
import org.vehicoule.engine.Tags
import org.vehicoule.engine.makeList
import org.vehicoule.engine.seeds
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent

/** Rules 11 and 12 on two devices that lived their own lives with the same songs. */
class RestoreRandomTest {
    @Test
    fun `whatever both have, nothing is lost and the second time changes nothing`() = runBlocking {
        for (seed in seeds(12)) {
            val one = Phone()
            val two = Phone()
            try {
                val random = Random(seed)
                one.live(random)
                two.live(random)
                check(one, two, "seed $seed, there")
                one.live(random)
                check(two, one, "seed $seed, back")
                check(one, two, "seed $seed, there again")
            } finally {
                one.close()
                two.close()
            }
        }
    }

    /** The same song as two plugins give it. */
    private fun song(n: Int, plugin: String) =
        online(
            "$n",
            if (plugin == "north") "Sóng $n" else "Song $n",
            100_000L + n * 10_000,
            plugin = plugin,
        )

    private suspend fun Phone.live(random: Random) = run {
        repeat(12) { step ->
            val item = song(random.nextInt(6), if (random.nextBoolean()) "north" else "south")
            when (random.nextInt(9)) {
                0 -> library.like(item, true)
                1 -> library.like(item, false)
                2 -> library.save(listOf(item), true)
                3 -> library.finish(listOf(item), true)
                4 -> library.makeList(Universe.MUSIC, "List $step", listOf(item, item))
                5 -> {
                    val list =
                        library.lists(Universe.MUSIC).first().randomOrNull(random) ?: return@repeat
                    library.entries(list.id).first().randomOrNull(random)?.let {
                        library.removeFromList(setOf(it.id))
                    }
                    library.addToList(list.id, listOf(item))
                }
                6 -> {
                    library.like(item, true)
                    val known = known(item.id)
                    sql(
                        "INSERT OR IGNORE INTO play(item_id, started_at_ms, played_ms) VALUES (?, ?, 1)",
                        known.value,
                        random.nextInt(1, 5) * 1_000,
                    )
                }
                7 -> {
                    library.save(listOf(item), true)
                    progress(known(item.id), 1_000, 50, at = random.nextLong(1, 1_000_000))
                }
                else -> {
                    val n = random.nextInt(6)
                    val tags = Tags("song $n", "Ana Ferreira", durationMs = 100_500L + n * 10_000)
                    // Two copies of one song happen too: then nobody can tell which one it was.
                    folders.put("/m", "$n-${random.nextInt(2)}.mp3", tags, bytes = 1_000L + n)
                    library.addFolder("/m", "Music")
                }
            }
        }
    }

    /** The row an ID leads to. */
    private fun Phone.known(id: ItemId) =
        ItemId(
            rows("SELECT item_id FROM merged WHERE id = '${id.value}'").singleOrNull() ?: id.value,
        )

    /** One line for each thing the user did, on the item it is on now. */
    private fun Phone.done(): Set<Pair<String, String>> =
        listOf(
                "SELECT 'saved' || '|' || item_id FROM mark WHERE saved_at_ms IS NOT NULL",
                "SELECT 'liked' || '|' || item_id FROM mark WHERE liked_at_ms IS NOT NULL",
                "SELECT 'finished' || '|' || item_id FROM mark WHERE finished_at_ms IS NOT NULL",
                "SELECT 'at least ' || updated_at_ms || '|' || item_id FROM progress",
                "SELECT 'played ' || started_at_ms || '|' || item_id FROM play",
                "SELECT 'entry ' || id || ' of ' || list_id || '|' || item_id FROM user_list_entry",
                "SELECT 'list ' || id || ' ' || title || '|' FROM user_list",
                "SELECT 'from ' || plugin_id || ' ' || external_id || '|' || item_id FROM source",
                "SELECT 'file ' || location || '|' || item_id FROM file",
            )
            .flatMap(::rows)
            .map { it.substringBeforeLast('|') to it.substringAfterLast('|') }
            .toSet()

    private suspend fun check(from: Phone, to: Phone, name: String) {
        lateinit var backup: ByteArray
        from.run { backup = settings.backup() }
        val before = to.done()
        to.run { assertEquals(Answer.Ok(Unit), settings.restore(backup), name) }
        val after = to.done()
        val lost =
            before
                .map { (what, id) -> what to if (id.isEmpty()) id else to.known(ItemId(id)).value }
                .filterNot { it in after || (it.first.startsWith("at least ") && later(it, after)) }
        assertEquals(emptyList(), lost, "$name: lost")
        // What it brought is there too, on whatever item it is now.
        val kinds = setOf("entry", "list", "played")
        val brought =
            from.done().map { it.first }.filter { it.substringBefore(' ') in kinds }.toSet()
        assertEquals(emptySet(), brought - after.map { it.first }.toSet(), "$name: not brought")
        to.run {
            val once = to.dump()
            assertEquals(Answer.Ok(Unit), settings.restore(backup), name)
            assertSameContent(once, to.dump(), "$name: the second time")
        }
    }

    private fun later(old: Pair<String, String>, after: Set<Pair<String, String>>): Boolean {
        fun at(what: String) = what.removePrefix("at least ").toLongOrNull()
        val time = checkNotNull(at(old.first))
        return after.any { (what, id) -> id == old.second && (at(what) ?: -1) >= time }
    }
}
