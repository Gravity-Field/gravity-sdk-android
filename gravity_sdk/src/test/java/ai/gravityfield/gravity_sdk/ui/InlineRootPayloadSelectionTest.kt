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

    @Test fun emptyProductsRejectSelectedRootWithoutFallingThrough() {
        for (slots in listOf(null, emptyList<ai.gravityfield.gravity_sdk.models.Slot>())) {
            val rejected = content("empty").copy(products = ai.gravityfield.gravity_sdk.models.Products("s", false, null, slots, null, null))
            org.junit.Assert.assertNull(campaign(listOf(rejected, content("later"))).inlineRootContent())
        }
    }

    @Test fun mixedContentWithEmptyProductsIsAlsoRejected() {
        val mixed = CampaignContent.fromJson(mapOf(
            "contentId" to "mixed", "contentType" to "native", "deliveryMethod" to "inline",
            "products" to mapOf("strategyId" to "s", "fallback" to false, "slots" to emptyList<Any>()),
            "variables" to mapOf("elements" to listOf(mapOf("type" to "text", "text" to "Mixed"))),
        ))
        org.junit.Assert.assertNull(campaign(listOf(mixed)).inlineRootContent())
    }

    @Test fun nonemptyProductsRemainEligible() {
        val populated = content("products").copy(products = ai.gravityfield.gravity_sdk.models.Products("s", false, null,
            listOf(ai.gravityfield.gravity_sdk.models.Slot(emptyMap(), false, 1, null, null)), null, null))
        assertEquals(populated, campaign(listOf(populated)).inlineRootContent())
    }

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

    @Test fun listIncludesAllValidRootsAndSkipsRootlessCampaigns() {
        val first = content("first")
        val response = ai.gravityfield.gravity_sdk.network.ContentResponse(null, listOf(
            campaign(listOf(content("zero", 0), content("one", 1))),
            campaign(listOf(content("empty").copy(products = ai.gravityfield.gravity_sdk.models.Products("s", false, null, emptyList(), null, null)))),
            campaign(listOf(content("step", 1)), listOf(first, content("second"))),
        ))
        val method = Class.forName("ai.gravityfield.gravity_sdk.ui.GravityInlineListViewKt")
            .getDeclaredMethod("inlineListItems", ai.gravityfield.gravity_sdk.network.ContentResponse::class.java)
            .apply { isAccessible = true }
        val items = method.invoke(null, response) as List<*>
        assertEquals(2, items.size)
        val getter = items.first()!!.javaClass.getDeclaredMethod("getContent").apply { isAccessible = true }
        assertEquals(listOf(first, content("second")), items.map { getter.invoke(it) })
    }

    @Test fun listSortsAllPayloadsAndCampaignsStablyWithMissingIndexZero() {
        fun indexed(id: String, index: Int?) = content(id).copy(variables =
            ai.gravityfield.gravity_sdk.models.Variables.fromJson(mapOf("index" to index)))
        val response = ai.gravityfield.gravity_sdk.network.ContentResponse(null, listOf(
            campaign(listOf(indexed("last", 9), indexed("zero-a", null)), listOf(indexed("first", -2))),
            campaign(listOf(indexed("zero-b", 0), indexed("middle", 2))),
        ))
        val method = Class.forName("ai.gravityfield.gravity_sdk.ui.GravityInlineListViewKt")
            .getDeclaredMethod("inlineListItems", ai.gravityfield.gravity_sdk.network.ContentResponse::class.java)
            .apply { isAccessible = true }
        val items = method.invoke(null, response) as List<*>
        val getter = items.first()!!.javaClass.getDeclaredMethod("getContent").apply { isAccessible = true }
        assertEquals(listOf("first", "zero-a", "zero-b", "middle", "last"), items.map { (getter.invoke(it) as CampaignContent).contentId })
    }

    @Test fun listRejectsEachInvalidRootIndependently() {
        val invalid = content("empty").copy(products = ai.gravityfield.gravity_sdk.models.Products("s", false, null, null, null, null))
        val response = ai.gravityfield.gravity_sdk.network.ContentResponse(null, listOf(campaign(listOf(invalid, content("valid")))))
        val method = Class.forName("ai.gravityfield.gravity_sdk.ui.GravityInlineListViewKt")
            .getDeclaredMethod("inlineListItems", ai.gravityfield.gravity_sdk.network.ContentResponse::class.java)
            .apply { isAccessible = true }
        assertEquals(1, (method.invoke(null, response) as List<*>).size)
    }

    @Test fun listRegistersEveryCardClaimAndRetainsIndependentPlacementCopies() {
        val response = ai.gravityfield.gravity_sdk.network.ContentResponse(null, listOf(
            campaign(listOf(content("first"), content("second")), listOf(content("third"))),
        ))
        val a = response.preparingInlineVisibility()
        val b = response.preparingInlineVisibility()
        a.registerInlineVisibleImpressions(list = true)
        b.registerInlineVisibleImpressions(list = true)
        for (placement in listOf(a, b)) {
            val contents = placement.data.single().payload.flatMap { it.contents }
            contents.forEach {
                assertEquals(ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim.HostReport.FIRST,
                    it.inlineVisibleImpression.claimHost().report)
            }
            placement.registerInlineVisibleImpressions(list = true)
            contents.forEach {
                assertEquals(ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim.HostReport.DUPLICATE,
                    it.inlineVisibleImpression.claimHost().report)
            }
            placement.registerInlineVisibleImpressions(list = true, reset = true)
            contents.forEach {
                assertEquals(ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim.HostReport.FIRST,
                    it.inlineVisibleImpression.claimHost().report)
            }
        }
    }
}
