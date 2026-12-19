package ai.gravityfield.gravity_sdk.models

internal const val DEFAULT_SNACKBAR_DURATION_MS = 4000L

/**
 * Parsed snackbar duration survives Variables.copy() when this frame is retained.
 * It is kept outside the primary constructor to retain existing constructor/copy signatures.
 * Generated FrameUI.copy() carries only container/close and drops parsed duration metadata;
 * retain this frame or reparse the full frame JSON when preparing content.
 */
data class FrameUI(
    val container: Container,
    val close: Close?
) {
    /**
     * Parsed wire handle, outside the primary constructor to retain constructor/copy signatures.
     * Generated copy() and direct construction do not carry the handle. Retain this FrameUI in
     * preparation handlers, or reparse the full frame JSON when rebuilding it.
     * filteringProducts retains the existing Variables/FrameUI objects and preserves this value.
     */
    var dragHandle: DragHandle? = null
        private set

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): FrameUI {
            val duration = parsedSnackbarDuration(json["params"])
            return FrameUI(
                snackbarDurationMillis = duration.millis,
                container = Container.fromJson(json["container"] as Map<String, Any?>),
                close = json["close"]?.let { Close.fromJson(it as Map<String, Any?>) },
                invalidSnackbarDurationType = duration.invalidType,
            ).also { it.dragHandle = DragHandle.fromJson(json["dragHandle"]) }
        }
    }

    internal var snackbarDurationMillis: Long? = null
        private set

    // Report after CampaignContent decoding, where the content ID is available.
    internal var invalidSnackbarDurationType: String? = null
        private set

    internal constructor(snackbarDurationMillis: Long?, container: Container, close: Close?, invalidSnackbarDurationType: String? = null) : this(container, close) {
        this.snackbarDurationMillis = snackbarDurationMillis
        this.invalidSnackbarDurationType = invalidSnackbarDurationType
    }

}


private data class ParsedSnackbarDuration(val millis: Long?, val invalidType: String? = null)

private fun invalidSnackbarDuration(value: Any): ParsedSnackbarDuration {
    val type = when (value) {
        is String -> "string"
        is Boolean -> "boolean"
        is Number -> "number"
        is List<*>, is Array<*> -> "array"
        else -> "object"
    }
    return ParsedSnackbarDuration(DEFAULT_SNACKBAR_DURATION_MS, type)
}

private fun parsedSnackbarDuration(params: Any?): ParsedSnackbarDuration {
    if (params == null) return ParsedSnackbarDuration(null)
    if (params !is Map<*, *>) return invalidSnackbarDuration(params)
    val duration = params["duration"] ?: return ParsedSnackbarDuration(null)
    if (duration !is Number) return invalidSnackbarDuration(duration)
    val seconds = duration.toDouble()
    if (!seconds.isFinite() || seconds < 1) return invalidSnackbarDuration(duration)
    if (seconds >= Long.MAX_VALUE / 1000.0) return ParsedSnackbarDuration(Long.MAX_VALUE)
    return ParsedSnackbarDuration(seconds.toLong() * 1000L)
}
