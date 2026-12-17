package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.network.ContentResponse
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class MalformedContentObjectsTest(private val path: String, private val malformed: Any) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} = {1}")
        fun cases(): List<Array<Any>> = listOf(
            "variables", "products", "custom", "items", "events", "events.0",
            "variables.frameUI", "variables.onLoad", "variables.onImpression",
            "variables.onVisibleImpression", "variables.onClose",
            "variables.frameUI.container", "variables.frameUI.close",
            "variables.frameUI.container.style", "variables.frameUI.container.onClick",
            "variables.elements.0.style", "variables.elements.0.onClick",
            "variables.elements.0.itemCard", "variables.elements.0.style.size",
            "variables.elements.0.style.margin", "variables.elements.0.style.padding",
            "variables.elements.0.style.textStyle", "variables.elements.0.style.positioned",
        ).flatMap { path -> listOf<Any>("bad", 42, true, listOf("bad")).map { arrayOf(path, it) } } + listOf(
            arrayOf("variables.frameUI", emptyMap<String, Any?>()),
            arrayOf("variables.frameUI", mapOf("container" to null)),
            arrayOf("events.0", emptyMap<String, Any?>()),
            arrayOf("items.0", emptyMap<String, Any?>()),
            arrayOf("variables.elements.0", emptyMap<String, Any?>()),
        )
    }

    private fun content(id: String): MutableMap<String, Any?> = mutableMapOf(
        "contentId" to id, "contentType" to "native", "deliveryMethod" to "modal",
    )

    @Suppress("UNCHECKED_CAST")
    private fun nested(parts: List<String>): Any? {
        if (parts.isEmpty()) return malformed
        return if (parts.first() == "0") listOf(nested(parts.drop(1)))
        else mutableMapOf<String, Any?>(parts.first() to nested(parts.drop(1))).also {
            if (parts.first() in listOf("style", "onClick", "itemCard")) it["type"] = "text"
            if (parts.first() == "close") it["container"] = emptyMap<String, Any?>()
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun malformedUnitsDoNotDiscardValidSiblingsOrCampaigns() {
        val bad = content("bad").apply { putAll(nested(path.split('.')) as Map<String, Any?>) }
        fun variation(contents: List<Any?>) = mapOf(
            "campaignId" to "c", "experienceId" to "e", "variationId" to "v",
            "decisionId" to "d", "contents" to contents,
        )
        val response = ContentResponse.fromJson(mapOf("data" to listOf(
            mapOf("payload" to listOf(variation(listOf(content("before"), bad, content("after"))))),
            mapOf("payload" to listOf(variation(listOf(content("other"))))),
        )))
        val preservesContent = path.startsWith("items") || path == "events.0" || (path == "events" && malformed is List<*>)
        val expected = if (preservesContent) listOf("before", "bad", "after") else listOf("before", "after")
        assertEquals(expected, response.data[0].payload[0].contents.map { it.contentId })
        if (path.startsWith("items")) assertEquals(emptyList<Item>(), response.data[0].payload[0].contents[1].items)
        if (preservesContent && path.startsWith("events")) assertEquals(emptyList<Event>(), response.data[0].payload[0].contents[1].events)
        assertEquals(listOf("other"), response.data[1].payload[0].contents.map { it.contentId })
    }
}
