package ai.gravityfield.gravity_sdk.models

enum class Action {
    LOAD,
    IMPRESSION,
    VISIBLE_IMPRESSION,
    CLOSE,
    COPY,
    CANCEL,
    FOLLOW_URL,
    FOLLOW_DEEPLINK,
    REQUEST_PUSH,
    REQUEST_TRACKING,
    OPEN_STEP,
    UNKNOWN,
    SUBMIT_FORM;

    companion object {
        fun fromString(type: String): Action {
            return when (type) {
                "load" -> LOAD
                "impression" -> IMPRESSION
                "visible_impression" -> VISIBLE_IMPRESSION
                "close" -> CLOSE
                "copy" -> COPY
                "cancel" -> CANCEL
                "follow_url" -> FOLLOW_URL
                "follow_deeplink" -> FOLLOW_DEEPLINK
                "request_push" -> REQUEST_PUSH
                "request_tracking" -> REQUEST_TRACKING
                "open_step" -> OPEN_STEP
                "submit_form" -> SUBMIT_FORM
                else -> UNKNOWN
            }
        }
    }
}

data class Event(
    val type: Action,
    val urls: List<String>,
) {
    /** Type as the server sent it; [type] is UNKNOWN for names that are not an [Action]. */
    internal var rawType: String? = null
        private set

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): Event {
            val rawType = json["type"] as String
            return Event(
                type = Action.fromString(rawType),
                urls = eventUrls(json)
            ).also { it.rawType = rawType }
        }
    }
}

enum class ProductAction {
    VISIBLE_IMPRESSION,
    CLICK,
    UNKNOWN;

    companion object {
        fun fromString(type: String): ProductAction {
            return when (type) {
                "visible_impression" -> VISIBLE_IMPRESSION
                "click" -> CLICK
                else -> UNKNOWN
            }
        }
    }
}

data class ProductEvent(
    val type: ProductAction,
    val urls: List<String>,
) {
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): ProductEvent {
            return ProductEvent(
                type = ProductAction.fromString(json["type"] as String),
                urls = eventUrls(json)
            )
        }
    }
}

private fun eventUrls(json: Map<String, Any?>): List<String> {
    val urls = json["urls"] as List<*>
    require(urls.all { it is String })
    return urls.map { it as String }
}

/** A malformed tracking entry does not invalidate its content or product. */
internal fun <T> parseEventEntries(value: Any?, parse: (Map<String, Any?>) -> T): List<T>? {
    if (value == null) return null
    val entries = value as List<*>
    return entries.mapNotNull { entry ->
        try {
            @Suppress("UNCHECKED_CAST")
            parse(entry as Map<String, Any?>)
        } catch (_: Exception) {
            ai.gravityfield.gravity_sdk.utils.Logger.w("Response", "Skipping malformed event entry")
            null
        }
    }
}
