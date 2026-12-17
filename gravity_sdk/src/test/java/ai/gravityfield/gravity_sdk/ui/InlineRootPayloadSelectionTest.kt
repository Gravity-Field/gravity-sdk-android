package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CampaignVariation
import ai.gravityfield.gravity_sdk.network.Campaign
import org.junit.Assert.assertEquals
import org.junit.Test

class InlineRootPayloadSelectionTest {
    private fun content(id: String, step: Int? = null) = CampaignContent.fromJson(mapOf(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "inline", "step" to step,
    ))

    private fun campaign(vararg contents: List<CampaignContent>) = Campaign("slot",
        contents.mapIndexed { index, items -> CampaignVariation("campaign-$index", "e", "v", "d", items) })

    @Test fun rootInLaterPayloadIsSelected() {
        val root = content("root")
        assertEquals(root, campaign(listOf(content("step", 1)), listOf(content("later-step", 2), root)).inlineRootContent())
    }

    @Test fun emptyEarlierPayloadDoesNotHideRoot() {
        val root = content("root")
        assertEquals(root, campaign(emptyList(), listOf(root)).inlineRootContent())
    }

    @Test fun firstRootKeepsResponseOrderAcrossPayloads() {
        val first = content("first")
        assertEquals(first, campaign(listOf(first, content("second")), listOf(content("third"))).inlineRootContent())
    }

    @Test fun numberedContentIncludingZeroIsNeverARoot() {
        org.junit.Assert.assertNull(campaign(listOf(content("zero", 0), content("one", 1))).inlineRootContent())
        org.junit.Assert.assertNull(campaign(emptyList()).inlineRootContent())
        org.junit.Assert.assertNull((null as Campaign?).inlineRootContent())
    }

    @Test fun listUsesTheSameFirstRootAndSkipsRootlessCampaigns() {
        val first = content("first")
        val response = ai.gravityfield.gravity_sdk.network.ContentResponse(null, listOf(
            campaign(listOf(content("zero", 0), content("one", 1))),
            campaign(listOf(content("step", 1)), listOf(first, content("second"))),
        ))
        val method = Class.forName("ai.gravityfield.gravity_sdk.ui.GravityInlineListViewKt")
            .getDeclaredMethod("inlineListItems", ai.gravityfield.gravity_sdk.network.ContentResponse::class.java)
            .apply { isAccessible = true }
        val items = method.invoke(null, response) as List<*>
        assertEquals(1, items.size)
        val getter = items.single()!!.javaClass.getDeclaredMethod("getContent").apply { isAccessible = true }
        assertEquals(first, getter.invoke(items.single()))
    }
}
