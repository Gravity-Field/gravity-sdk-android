package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChooseWireSampleTest {
    @Test fun frozenSampleKeepsTheWholeNativeEnvelopeAndDemux() = runTest {
        val fixture = JSONObject(javaClass.getResource("/feature-parity/choose.json")!!.readText()).getJSONArray("samples").getJSONObject(0)
        val request = fixture.getJSONObject("request")
        val json = Json { ignoreUnknownKeys = true }
        val deviceJson = JSONObject(request.getJSONObject("device").toString())
        for (field in listOf("tracking", "permission")) if (!deviceJson.has(field)) deviceJson.put(field, JSONObject.NULL)
        val device = json.decodeFromString<Device>(deviceJson.toString())
        ChooseBatchingWireTest.Harness(this, request.getString("sec"), device) { 200 to fixture.getJSONObject("response").toString() }.use { h ->
            h.warm(json.decodeFromString<User>(request.getJSONObject("user").toString()))
            val page = json.decodeFromString<PageContext>(request.getJSONObject("ctx").toString())
            val options = json.decodeFromString<Options>(request.getJSONObject("options").toString())
            val data = request.getJSONArray("data")
            val results = (0 until data.length()).map { index -> async {
                val item = data.getJSONObject(index)
                val settings = json.decodeFromString<ContentSettings>(item.getJSONObject("option").toString())
                val rules = item.optJSONArray("rules")?.let { json.decodeFromString<List<RtRule>>(it.toString()) }
                if (item.has("selector")) h.repo.chooseBySelector(item.getString("selector"), options, settings, pageContext = page, rules = rules)
                else h.repo.chooseByCampaignId(item.getString("campaignId"), options, settings, pageContext = page, rules = rules)
            } }
            val expected = fixture.getJSONObject("expectedOutcome").getJSONObject("campaign_ids_by_request")
            results.forEachIndexed { index, result ->
                val item = data.getJSONObject(index)
                val key = item.optString("selector", item.optString("campaignId"))
                val wanted = expected.getJSONArray(key)
                assertEquals((0 until wanted.length()).map { wanted.getString(it) }, result.await()!!.data.flatMap { it.payload }.map { it.campaignId })
            }
            // Device optional properties still encode as null; User follows the shared omission contract.
            val nativeExpected = JSONObject(request.toString())
            for (field in listOf("tracking", "permission")) if (!nativeExpected.getJSONObject("device").has(field)) nativeExpected.getJSONObject("device").put(field, JSONObject.NULL)
            assertEquals(Json.parseToJsonElement(nativeExpected.toString()), Json.parseToJsonElement(h.bodies.single().toString()))
        }
    }
}
