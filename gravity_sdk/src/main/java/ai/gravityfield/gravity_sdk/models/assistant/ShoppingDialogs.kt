package ai.gravityfield.gravity_sdk.models.assistant

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/** Page of `GET /shopping/dialogs`. */
internal data class ShoppingDialogsPage(
    val items: List<ShoppingDialog>,
    /** Cursor of the next page; null when there are no more pages. */
    val nextCursor: String?,
) {
    companion object {
        /** Returns null without an `items` array; rows without a threadId are skipped. */
        fun fromJson(json: Map<String, Any?>): ShoppingDialogsPage? {
            val items = json["items"] as? List<*> ?: return null
            val pagination = json["pagination"] as? Map<*, *>
            val nextCursor = (pagination?.get("nextCursor") as? String)
                ?.takeIf { pagination["hasMore"] == true && it.isNotEmpty() }

            return ShoppingDialogsPage(
                items = items.mapNotNull { item -> (item as? Map<*, *>)?.let { ShoppingDialog.fromJson(it) } },
                nextCursor = nextCursor,
            )
        }
    }
}

internal data class ShoppingDialog(
    val threadId: String,
    val title: String?,
    /** Time of the last message, or of the creation if there are no messages; epoch millis. */
    val updatedAtMillis: Long?,
) {
    companion object {
        fun fromJson(json: Map<*, *>): ShoppingDialog? {
            val threadId = (json["threadId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
            return ShoppingDialog(
                threadId = threadId,
                title = (json["title"] as? String)?.takeIf { it.isNotBlank() },
                updatedAtMillis = parseIsoMillis(json["lastMessageAt"] as? String)
                    ?: parseIsoMillis(json["createdAt"] as? String),
            )
        }
    }
}

private val ISO_DATE_TIME = Regex("""(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(\.\d+)?(Z|[+-]\d{2}:?\d{2})""")

/** Parses an ISO 8601 date-time with seconds and a zone offset into epoch millis. */
internal fun parseIsoMillis(raw: String?): Long? {
    val match = raw?.let { ISO_DATE_TIME.matchEntire(it.trim()) } ?: return null
    val (dateTime, fraction, offset) = match.destructured
    val zone = if (offset == "Z") "+0000" else offset.replace(":", "")

    val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).apply { isLenient = false }
    val seconds = try {
        format.parse(dateTime + zone)?.time
    } catch (e: ParseException) {
        null
    } ?: return null

    val millis = if (fraction.isEmpty()) 0 else fraction.drop(1).take(3).padEnd(3, '0').toInt()
    return seconds + millis
}
