package org.vehicoule.engine.backup

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.vehicoule.api.Answer
import org.vehicoule.api.Shelf
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.seeds
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.assertSameContent

/** Rules 9 and 10: a backup changed by hand, or on purpose, never breaks the library. */
class AlteredBackupTest {
    private val phone = Phone()
    private val other = Phone()

    @AfterTest
    fun clean() {
        phone.close()
        other.close()
    }

    private val wrong: List<JsonElement?> =
        listOf(
            null,
            JsonNull,
            JsonPrimitive("zz"),
            JsonPrimitive(-1),
            JsonPrimitive(1e300),
            JsonArray(emptyList()),
        )

    /** The same JSON, each time with one value taken away or replaced by a wrong one. */
    private fun JsonElement.altered(random: Random): List<Pair<String, JsonElement?>> =
        when (this) {
            is JsonObject ->
                flatMap { (name, value) ->
                    value.altered(random).map { (path, new) ->
                        "$name $path" to
                            JsonObject(if (new == null) this - name else this + (name to new))
                    }
                }
            // A few of each table say as much as all of them.
            is JsonArray ->
                take(3).flatMapIndexed { i, value ->
                    value.altered(random).map { (path, new) ->
                        "$i $path" to JsonArray(take(i) + listOfNotNull(new) + drop(i + 1))
                    }
                }
            else -> emptyList()
        } + wrong.random(random).let { "became $it" to it }

    /** Reads what the screens read: a bad value in the library would throw here. */
    private suspend fun LocalEngine.look() {
        for (universe in Universe.entries) {
            for (shelf in Shelf.entries) library.shelf(shelf, universe).first()
            for (list in library.lists(universe).first()) library.entries(list.id).first()
            library.history(universe).first()
        }
    }

    @Test
    fun `whatever is changed in it, all of it goes in or nothing does`() = runBlocking {
        phone.fill()
        lateinit var backup: ByteArray
        phone.run { backup = settings.backup() }
        val json = Json.parseToJsonElement(gunzip(backup))
        val changes =
            seeds(1).flatMap { seed ->
                json.altered(Random(seed)).mapNotNull { (path, new) ->
                    new?.let { "seed $seed, $path" to it }
                }
            }
        assertTrue(changes.size > 50, "${changes.size} changes")
        var refused = 0
        other.run(timeoutMs = 120_000) {
            for ((path, new) in changes) {
                val before = other.dump()
                val answer = settings.restore(gzip("$new"))
                if (answer is Answer.Failed) {
                    refused++
                    assertSameContent(before, other.dump(), path)
                }
                assertEquals(
                    emptyList(),
                    other.rows("SELECT \"table\" FROM pragma_foreign_key_check"),
                    path,
                )
                look()
            }
            // And the real one still goes in.
            assertEquals(Answer.Ok(Unit), settings.restore(backup))
        }
        assertTrue(refused > 0, "everything was accepted")
    }
}
