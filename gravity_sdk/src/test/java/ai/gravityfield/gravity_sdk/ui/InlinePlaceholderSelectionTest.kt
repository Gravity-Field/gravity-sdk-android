package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CampaignVariation
import ai.gravityfield.gravity_sdk.network.Campaign
import org.junit.Assert.*
import org.junit.Test

class InlinePlaceholderSelectionTest {
    private fun content(id: String, placeholder: String?, step: Int? = null, invalid: Boolean = false) = CampaignContent.fromJson(mapOf(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "inline",
        "placeholderId" to placeholder, "step" to step,
    ) + if (invalid) mapOf("products" to mapOf("strategyId" to "s", "fallback" to false, "slots" to emptyList<Any>())) else emptyMap())
    private fun variation(vararg contents: CampaignContent) = CampaignVariation("c", "e", "v", "d", contents.toList())

    @Test fun selectsFirstMatchingRootAcrossVariations() {
        val campaign = Campaign("slot", listOf(variation(content("default", null), content("step", "p", 1)),
            variation(content("wanted", "p"), content("later", "p"))))
        assertEquals("wanted", campaign.inlineRootContent("p")?.contentId)
        assertEquals("default", campaign.inlineRootContent()?.contentId)
        assertNull(campaign.inlineRootContent("missing"))
    }

    @Test fun invalidMatchedProductsDoNotFallThrough() {
        val campaign = Campaign("slot", listOf(variation(content("invalid", "p", invalid = true), content("valid", "p"))))
        assertNull(campaign.inlineRootContent("p"))
    }

    @Test fun listStillKeepsAllValidRoots() {
        val campaign = Campaign("slot", listOf(variation(content("default", null), content("p", "p"), content("step", "p", 1))))
        assertEquals(listOf("default", "p"), campaign.inlineListRootContents().map { it.contentId })
    }
}
