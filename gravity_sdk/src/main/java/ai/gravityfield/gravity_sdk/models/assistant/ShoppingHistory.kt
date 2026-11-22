package ai.gravityfield.gravity_sdk.models.assistant

/** Response of `POST /shopping/history`; messages go from old to new. */
internal data class ShoppingHistory(
    val items: List<ShoppingHistoryItem>,
) {
    companion object {
        /** Returns null without an `items` array; messages without text and answers without a response are skipped. */
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): ShoppingHistory? {
            val items = json["items"] as? List<*> ?: return null
            val messageFormat = json["messageFormat"]
            return ShoppingHistory(
                items = items.mapNotNull { item ->
                    (item as? Map<String, Any?>)?.let { ShoppingHistoryItem.fromJson(it, messageFormat) }
                },
            )
        }
    }
}

internal sealed interface ShoppingHistoryItem {

    data class Question(val id: String?, val text: String) : ShoppingHistoryItem

    /** [response] carries the answer id as its assistantMessageId; [reaction] is the saved rating, if any. */
    data class Answer(
        val response: ShoppingGenerateResponse,
        val reaction: String?,
    ) : ShoppingHistoryItem

    companion object {
        fun fromJson(json: Map<String, Any?>, messageFormat: Any?): ShoppingHistoryItem? {
            val id = (json["id"] as? String)?.takeIf { it.isNotBlank() }
            return when (json["role"]) {
                "user" -> questionText(json["content"])?.let { Question(id, it) }

                "assistant" -> {
                    if (json["response"] !is Map<*, *>) return null
                    Answer(
                        response = ShoppingGenerateResponse.fromJson(
                            mapOf(
                                "response" to json["response"],
                                "messageFormat" to messageFormat,
                                "assistantMessageId" to id,
                                "events" to json["events"],
                            )
                        ),
                        reaction = (json["feedback"] as? Map<*, *>)?.get("reaction") as? String,
                    )
                }

                else -> null
            }
        }

        /** A string, or the text parts of a content array joined by line breaks. */
        private fun questionText(content: Any?): String? {
            val text = when (content) {
                is String -> content
                is List<*> -> content.mapNotNull { part ->
                    when (part) {
                        is String -> part
                        is Map<*, *> -> (part["text"] as? String)
                            ?.takeIf { part["type"] == null || part["type"] == "text" }
                        else -> null
                    }
                }.joinToString("\n")
                else -> null
            }
            return text?.takeIf { it.isNotBlank() }
        }
    }
}
