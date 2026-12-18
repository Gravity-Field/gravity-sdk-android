package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.ContentResponse
import org.junit.Assert.*
import org.junit.Test

class InlinePlaceholderRootTest {
    private fun content(id: String, placeholder: String? = null, step: Int? = null) = CampaignContent.fromJson(mapOf(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "inline",
        "placeholderId" to placeholder, "step" to step,
    ))
    private fun campaign(vararg contents: List<CampaignContent>) = Campaign("slot",
        contents.mapIndexed { i, items -> CampaignVariation("c-$i", "e", "v", "d", items) })

    @Test fun singleSkipsPlaceholderRootsIncludingEmptyIdsAcrossPayloads() {
        val root = content("root")
        assertSame(root, campaign(listOf(content("addressed", "slot"), content("empty-id", "")),
            listOf(content("step", step = 0), root, content("later"))).inlineRootContent())
    }

    @Test fun onlyPlaceholderAndNumberedContentHasNoSingleRoot() {
        assertNull(campaign(listOf(content("addressed", "slot"), content("step", step = 1))).inlineRootContent())
    }

    @Test fun placementCopiesKeepPlaceholderSelection() {
        val response = ContentResponse(null, listOf(campaign(listOf(content("addressed", "slot"), content("root")))))
        val prepared = response.preparingInlineVisibility()
        val original = response.data.single().payload.single().contents.first()
        val copied = prepared.data.single().payload.single().contents.first()
        assertNotSame(original, copied)
        assertEquals("slot", copied.placeholderId)
        assertEquals("root", prepared.data.single().inlineRootContent()?.contentId)
    }

    @Test fun productFilteringKeepsPlaceholderMetadata() {
        val addressed = content("addressed", "slot").copy(products = Products("s", false, null,
            listOf(Slot(emptyMap(), false, 1, null, null)), null, null))
        // Parsing establishes metadata independently of the generated public copy API.
        val parsed = CampaignContent.fromJson(mapOf("contentId" to "addressed", "contentType" to "native",
            "deliveryMethod" to "inline", "placeholderId" to "slot", "products" to mapOf("strategyId" to "s",
                "fallback" to false, "slots" to listOf(mapOf("strId" to 1, "fallback" to false, "item" to emptyMap<String, Any>())))))
        val filtered = parsed.filteringProducts { true }!!
        assertEquals(addressed.products, filtered.products)
        assertEquals("slot", filtered.placeholderId)
        assertNull(campaign(listOf(filtered)).inlineRootContent())
    }

    @Test fun nonStringPlaceholderIdsAreAbsent() {
        for (value in listOf(12, 1.5, true, emptyList<Any>(), emptyMap<String, Any>())) {
            val parsed = CampaignContent.fromJson(mapOf("contentId" to "root", "contentType" to "native",
                "deliveryMethod" to "inline", "placeholderId" to value))
            assertNull(parsed.placeholderId)
            assertSame(parsed, campaign(listOf(parsed)).inlineRootContent())
        }
    }

    @Test fun publicConstructorCopyAndComponentsKeepTheirOriginalShape() {
        val type = CampaignContent::class.java
        assertTrue(type.constructors.any { it.parameterCount == 10 })
        assertTrue(type.methods.any { it.name == "copy" && it.parameterCount == 10 })
        assertEquals((1..10).map { "component$it" }.toSet(), type.methods.filter { it.name.matches(Regex("component\\d+")) }.map { it.name }.toSet())
        assertFalse(type.methods.any { it.name == "getPlaceholderId" })
    }

    @Test fun invalidFirstEligibleRootDoesNotFallThroughToLaterRoot() {
        val invalid = content("invalid").copy(products = Products("s", false, null, emptyList(), null, null))
        assertNull(campaign(listOf(content("addressed", "slot"), invalid, content("later"))).inlineRootContent())
    }

    @Test fun listsKeepPlaceholderAddressedRootsIncludingEmptyIds() {
        val roots = listOf(content("addressed", "slot"), content("empty-id", ""), content("root"))
        assertEquals(roots, campaign(roots).inlineListRootContents())
    }

    @Test fun missingAndExplicitNullPlaceholderIdsAreEligible() {
        val missing = CampaignContent.fromJson(mapOf("contentId" to "missing", "contentType" to "native", "deliveryMethod" to "inline"))
        assertSame(missing, campaign(listOf(missing)).inlineRootContent())
        val explicitNull = content("null")
        assertSame(explicitNull, campaign(listOf(explicitNull)).inlineRootContent())
    }
}
