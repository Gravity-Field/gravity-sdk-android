package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.network.parseContentResponse
import ai.gravityfield.gravity_sdk.utils.resolveStep
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class OpenStepLookupTest(private val id: String, private val vector: JsonObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun vectors(): List<Array<Any>> {
            val text = requireNotNull(OpenStepLookupTest::class.java.getResourceAsStream("/open-step-lookup.json")).bufferedReader().use { it.readText() }
            return Json.parseToJsonElement(text).jsonObject.getValue("vectors").jsonArray.map {
                val vector = it.jsonObject
                arrayOf(vector.getValue("id").jsonPrimitive.content, vector)
            }
        }
    }

    @Test fun resolvesTheSharedCampaignStepContract() {
        val input = vector.getValue("input").jsonObject
        val campaign = parseContentResponse("""{"data":[${input.getValue("campaign")}]}""").data.data.single()
        val step = input["step"]?.jsonPrimitive?.intOrNull
        val expected = vector.getValue("expectedOutcome").jsonObject["targetContentId"]?.jsonPrimitive?.contentOrNull
        assertEquals(id, expected, resolveStep(campaign, step)?.contentId)
    }
}
