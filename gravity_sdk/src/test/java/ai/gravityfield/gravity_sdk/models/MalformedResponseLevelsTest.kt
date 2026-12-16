package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.LogLevel
import android.util.Log
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedResponseLevelsTest {
    private val originalLevel = Logger.logLevel
    @Before fun setup() { Logger.configure(LogLevel.DEBUG); ShadowLog.clear() }
    @After fun cleanup() { Logger.configure(originalLevel); ShadowLog.clear() }

    private fun content(id: String = "valid") = mapOf<String, Any?>(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "modal",
    )
    private fun variation() = mapOf<String, Any?>(
        "campaignId" to "campaign", "experienceId" to "e", "variationId" to "v", "decisionId" to "d",
        "contents" to listOf(content()),
    )
    private fun campaign() = mapOf("payload" to listOf(variation()))
    private fun response(campaigns: List<Any?>) = ContentResponse.fromJson(mapOf("data" to campaigns))
    private fun assertOneLocalWarning() {
        val logs = ShadowLog.getLogs()
        assertEquals(1, logs.size)
        assertEquals(Log.WARN, logs.single().type)
        assertNull(logs.single().throwable)
        assertFalse(logs.single().msg.contains("secret-server-value"))
        ShadowLog.clear()
    }

    @Test fun badContentsAreDroppedWithOneWarningEach() {
        for (bad in listOf<Any?>("secret-server-value", 42, true, listOf("bad"))) {
            val contents = listOf(content("before"), content("bad") + ("variables" to bad), content("after"))
            val result = response(listOf(mapOf("payload" to listOf(variation() + ("contents" to contents))), campaign()))
            assertEquals(listOf("before", "after"), result.data[0].payload[0].contents.map { it.contentId })
            assertEquals("valid", result.data[1].payload[0].contents.single().contentId)
            assertOneLocalWarning()
        }
    }

    @Test fun badItemsAreDroppedWithoutDroppingTheirContentOrValidItems() {
        val valid = mapOf("id" to "item", "values" to mapOf("name" to "kept"))
        for (bad in listOf(null, "secret-server-value", 42, true, emptyList<Any?>(), emptyMap<String, Any?>(), mapOf("id" to 42))) {
            val contents = listOf(content() + ("items" to listOf(valid, bad, valid)))
            val result = response(listOf(mapOf("payload" to listOf(variation() + ("contents" to contents)))))
            val parsed = result.data.single().payload.single().contents.single()
            assertEquals(listOf("item", "item"), parsed.items!!.map { it.id })
            assertEquals("kept", parsed.items[0].values["name"])
            assertOneLocalWarning()
        }
    }

    @Test fun malformedItemValuesDropOnlyTheirItem() {
        val valid = mapOf("id" to "item", "values" to mapOf("name" to "kept"))
        val invalidValues = listOf(null, 42, true, emptyList<Any?>(), emptyMap<String, Any?>()).map { mapOf("name" to it) }
        for (values in invalidValues) {
            val bad = mapOf("id" to "bad", "values" to values)
            val contents = listOf(content() + ("items" to listOf(valid, bad, valid)))
            val result = response(listOf(mapOf("payload" to listOf(variation() + ("contents" to contents)))))
            assertEquals(listOf("item", "item"), result.data.single().payload.single().contents.single().items!!.map { it.id })
            assertOneLocalWarning()
        }
    }

    @Test fun presentNonArrayItemsBecomeEmptyWhileAbsentAndNullStayNull() {
        for (bad in listOf("secret-server-value", 42, true, emptyMap<String, Any?>())) {
            val parsed = CampaignContent.fromJson(content() + ("items" to bad))
            assertEquals(emptyList<Item>(), parsed.items)
            assertOneLocalWarning()
        }
        assertNull(CampaignContent.fromJson(content()).items)
        assertNull(CampaignContent.fromJson(content() + ("items" to null)).items)
        assertTrue(ShadowLog.getLogs().isEmpty())
    }

    @Test fun badVariationsAreDroppedWithoutDiscardingTheirCampaign() {
        val badVariations = listOf<Any?>(null, "secret-server-value", 42, true, emptyList<Any?>()) +
            listOf(null, "bad", 42, true, emptyMap<String, Any?>()).map { variation() + ("contents" to it) } +
            listOf(null, 42, true, emptyList<Any?>(), emptyMap<String, Any?>()).map { variation() + ("campaignId" to it) } +
            listOf(variation() - "contents", variation() - "campaignId")
        for (bad in badVariations) {
            val result = response(listOf(mapOf("payload" to listOf(variation(), bad, variation())), campaign()))
            assertEquals(2, result.data[0].payload.size)
            assertEquals(1, result.data[1].payload.size)
            assertOneLocalWarning()
        }
    }

    @Test fun campaignWhoseVariationsAreAllDroppedRetainsEmptyPayload() {
        val malformedVariations = listOf(
            variation() + ("contents" to 42),
            variation() + ("campaignId" to false),
        )
        val result = response(listOf(mapOf("payload" to malformedVariations), campaign()))
        assertEquals(2, result.data.size)
        assertTrue(result.data[0].payload.isEmpty())
        assertEquals("valid", result.data[1].payload.single().contents.single().contentId)
        assertEquals(2, ShadowLog.getLogs().size)
        assertTrue(ShadowLog.getLogs().all { it.type == Log.WARN && it.throwable == null })
    }

    @Test fun badCampaignsAreDroppedWithoutDiscardingValidCampaigns() {
        val badCampaigns = listOf<Any?>(null, "secret-server-value", 42, true, emptyList<Any?>(), emptyMap<String, Any?>()) +
            listOf(null, "bad", 42, true, emptyMap<String, Any?>()).map { mapOf("payload" to it) }
        for (bad in badCampaigns) {
            val result = response(listOf(campaign(), bad, campaign()))
            assertEquals(2, result.data.size)
            assertTrue(result.data.all { it.payload.single().contents.single().contentId == "valid" })
            assertOneLocalWarning()
        }
    }

    @Test fun validOptionalFieldsAndPayloadsAreUnchangedAndSilent() {
        val json = content() + mapOf("variables" to null, "products" to null, "custom" to null, "events" to null, "items" to null)
        val parsed = CampaignContent.fromJson(json)
        assertNull(parsed.variables)
        assertNull(parsed.products)
        assertNull(parsed.custom)
        assertNull(parsed.events)
        assertNull(parsed.items)
        val items = listOf(mapOf("id" to "a"), mapOf("id" to "b", "values" to null), mapOf("id" to "c", "values" to emptyMap<String, String>()))
        assertEquals(listOf(emptyMap<String, String>(), emptyMap<String, String>(), emptyMap<String, String>()),
            CampaignContent.fromJson(content() + ("items" to items)).items!!.map { it.values })
        val result = response(listOf(campaign(), campaign()))
        assertEquals(2, result.data.size)
        assertTrue(ShadowLog.getLogs().isEmpty())
    }
}
