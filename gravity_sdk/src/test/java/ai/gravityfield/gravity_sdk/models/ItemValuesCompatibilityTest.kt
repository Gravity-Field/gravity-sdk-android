package ai.gravityfield.gravity_sdk.models

import org.junit.Assert.*
import org.junit.Test

class ItemValuesCompatibilityTest {
    @Test fun absentNullAndEmptyObjectValuesKeepTheItem() {
        for (fields in listOf(emptyMap(), mapOf("values" to null), mapOf("values" to emptyMap<String,String>()), mapOf("values" to emptyList<Any?>()))) {
            val item = Item.fromJson(mapOf("id" to "kept") + fields)
            assertEquals("kept", item.id)
            assertTrue(item.values.isEmpty())
        }
    }
    @Test fun nonObjectValuesSkipOnlyTheMalformedItem() {
        for (value in listOf(false, 42, "bad", listOf("bad"))) {
            assertThrows(IllegalArgumentException::class.java) { Item.fromJson(mapOf("id" to "bad", "values" to value)) }
            val content = CampaignContent.fromJson(mapOf("contentId" to "content", "contentType" to "native", "items" to listOf(
                mapOf("id" to "first"), mapOf("id" to "bad", "values" to value), mapOf("id" to "last", "values" to mapOf("title" to "Last")))))
            assertEquals(listOf("first", "last"), content.items!!.map { it.id })
        }
    }
}
