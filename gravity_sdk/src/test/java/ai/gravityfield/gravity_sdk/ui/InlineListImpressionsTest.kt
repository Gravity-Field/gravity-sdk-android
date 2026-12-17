package ai.gravityfield.gravity_sdk.ui

import kotlinx.serialization.json.*
import ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class InlineListImpressionsTest(private val id: String, private val vector: JsonObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun vectors(): List<Array<Any>> {
            val json = InlineListImpressionsTest::class.java.getResource("/shared/inline-list-impressions.json")!!.readText()
            return Json.parseToJsonElement(json).jsonObject.getValue("cases").jsonArray.map { arrayOf(it.jsonObject.getValue("id").jsonPrimitive.content, it.jsonObject) }
        }
    }
    @Test fun sharedContract() {
        var load = InlineListImpressions()
        val mounted = mutableSetOf<String>()
        val counts = mutableMapOf<String,IntArray>()
        vector.getValue("events").jsonArray.forEach { element ->
            val event = element.jsonObject
            val card = event["card"]?.jsonPrimitive?.content ?: ""
            val count = counts.getOrPut(card) { IntArray(2) }
            when (event.getValue("op").jsonPrimitive.content) {
                "mount" -> mounted.add(card)
                "dispose" -> mounted.remove(card)
                "frame" -> if(card in mounted && load.frame(card)) count[0]++
                "visibility" -> if(card in mounted && load.visible(card,event.getValue("fraction").jsonPrimitive.double)) count[1]++
                "new_load" -> { load = InlineListImpressions(); mounted.clear() }
                "page_changed" -> Unit
                else -> error("Unknown fixture operation")
            }
        }
        vector.getValue("expected").jsonObject.forEach { (card, expected) ->
            assertEquals("$id/$card", expected.jsonArray.map { it.jsonPrimitive.int }, (counts[card] ?: IntArray(2)).toList())
        }
    }
}
