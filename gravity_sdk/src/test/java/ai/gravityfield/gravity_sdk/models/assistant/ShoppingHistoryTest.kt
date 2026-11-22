package ai.gravityfield.gravity_sdk.models.assistant

import ai.gravityfield.gravity_sdk.assistant.text.AssistantMessageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShoppingHistoryTest {

    private val answer = mapOf(
        "id" to "shopping:assistant:answer-1",
        "role" to "assistant",
        "response" to mapOf(
            "contents" to listOf(
                mapOf("type" to "message", "value" to "Вот **рюкзаки**"),
                mapOf(
                    "type" to "products",
                    "shelf_id" to "shelf-1",
                    "value" to listOf(mapOf("name" to "Рюкзак", "sku" to "BAG-1")),
                ),
            ),
            "ui" to mapOf("suggests" to listOf("Покажите варианты")),
        ),
        "feedback" to mapOf("reaction" to "like"),
    )

    @Test fun answersUseTopLevelFormatAndKeepTheirId() {
        val history = ShoppingHistory.fromJson(mapOf("messageFormat" to "markdown", "items" to listOf(answer)))!!

        val item = history.items.single() as ShoppingHistoryItem.Answer
        assertEquals("shopping:assistant:answer-1", item.response.assistantMessageId)
        assertEquals(AssistantMessageFormat.Markdown, item.response.messageFormat)
        assertEquals(2, item.response.contents.size)
        assertEquals(listOf("Покажите варианты"), item.response.suggests)
        assertEquals("like", item.reaction)
    }

    @Test fun questionTextComesFromStringOrTextParts() {
        val history = ShoppingHistory.fromJson(
            mapOf(
                "items" to listOf(
                    mapOf("id" to "q-1", "role" to "user", "content" to "Нужен рюкзак"),
                    mapOf(
                        "role" to "user",
                        "content" to listOf(
                            "Для города",
                            mapOf("type" to "text", "text" to "до 3000"),
                            mapOf("type" to "image", "text" to "skipped"),
                        ),
                    ),
                ),
            )
        )!!

        assertEquals(
            listOf(
                ShoppingHistoryItem.Question("q-1", "Нужен рюкзак"),
                ShoppingHistoryItem.Question(null, "Для города\nдо 3000"),
            ),
            history.items,
        )
    }

    @Test fun unusableItemsAreSkipped() {
        val history = ShoppingHistory.fromJson(
            mapOf(
                "items" to listOf(
                    mapOf("role" to "user", "content" to "  "),
                    mapOf("role" to "assistant", "id" to "a-1"),
                    mapOf("role" to "system", "content" to "hidden"),
                    "not an object",
                    answer,
                ),
            )
        )!!

        assertEquals(1, history.items.size)
        assertEquals(AssistantMessageFormat.PlainText, (history.items.single() as ShoppingHistoryItem.Answer).response.messageFormat)
    }

    @Test fun missingItemsBreakTheContract() {
        assertNull(ShoppingHistory.fromJson(mapOf("messageFormat" to "markdown")))
        assertEquals(emptyList<ShoppingHistoryItem>(), ShoppingHistory.fromJson(mapOf("items" to emptyList<Any>()))!!.items)
    }
}
