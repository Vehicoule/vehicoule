package org.vehicoule.engine

import java.io.File
import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vehicoule.engine.plugins.Plugin
import org.vehicoule.engine.plugins.parseItemList

/**
 * How often [choose] is right on real lists, which are private: nothing they hold is printed. Does
 * nothing unless `VEHICOULE_MATCH_LISTS` names files, separated by `:`. Run it with `--rerun
 * --info`, to see what it prints.
 */
class MatchRateTest {
    private val nobody = Plugin("list", "", emptyList())

    private fun items(json: JsonArray) =
        checkNotNull(parseItemList(buildJsonObject { put("items", json) }, nobody)).items

    @Test
    fun `measure the lists`() {
        val lists =
            System.getenv("VEHICOULE_MATCH_LISTS").orEmpty().split(':').filter(String::isNotBlank)
        for ((number, list) in lists.withIndex()) {
            val outcomes = Json.parseToJsonElement(File(list).readText()).jsonArray.map(::judge)
            fun indexes(outcome: String) = outcomes.indices.filter { outcomes[it] == outcome }
            println("List $number, ${outcomes.size} wanted:")
            for (outcome in listOf("sure and right", "doubtful", "none")) println(
                "  $outcome: ${indexes(outcome).size}",
            )
            println("  sure and wrong: ${indexes(WRONG).size}, at ${indexes(WRONG)}")
        }
    }

    private fun judge(case: JsonElement): String {
        val wanted = items(JsonArray(listOf(case.jsonObject.getValue("wanted")))).single()
        val found = items(case.jsonObject.getValue("found").jsonArray)
        val right = case.jsonObject.getValue("right").jsonArray.map { it.jsonPrimitive.content }
        return when (val choice = choose(wanted, found)) {
            is Choice.Sure -> if (choice.item.source?.id in right) "sure and right" else WRONG
            is Choice.Doubtful -> "doubtful"
            Choice.None -> "none"
        }
    }

    private companion object {
        const val WRONG = "sure and wrong"
    }
}
