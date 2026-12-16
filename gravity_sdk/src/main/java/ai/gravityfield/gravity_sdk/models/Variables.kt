package ai.gravityfield.gravity_sdk.models


data class Variables(
    val frameUI: FrameUI?,
    val elements: List<Element>?,
    val onLoad: ContentActionModel?,
    val onImpression: ContentActionModel?,
    val onVisibleImpression: ContentActionModel?,
    val onClose: ContentActionModel?,
) {
    /**
     * Raw `variables` object exactly as it arrived from the server, including
     * keys that have no typed counterpart and null values. Empty for
     * [Variables] constructed by hand or via [copy] rather than parsed from JSON.
     * Kept out of the primary constructor so the public constructor, [copy],
     * equals and hashCode stay as they were.
     */
    var raw: Map<String, Any?> = emptyMap()
        private set

    internal constructor(
        frameUI: FrameUI?,
        elements: List<Element>?,
        onLoad: ContentActionModel?,
        onImpression: ContentActionModel?,
        onVisibleImpression: ContentActionModel?,
        onClose: ContentActionModel?,
        raw: Map<String, Any?>,
    ) : this(frameUI, elements, onLoad, onImpression, onVisibleImpression, onClose) {
        this.raw = raw
    }

    internal val tooltipSettings: TooltipSettings get() = TooltipSettings.fromJson(raw)

    /** Reads an arbitrary `variables` key, e.g. `variables["my-param"]`. */
    operator fun get(key: String): Any? = raw[key]

    /** Reads an arbitrary `variables` key and returns it only if it is a [T]. */
    inline fun <reified T> valueOf(key: String): T? = raw[key] as? T

    companion object {
        /** Match main's null cleaning everywhere except the newly defined form subtrees. */
        @Suppress("UNCHECKED_CAST")
        private fun cleanLegacyValues(value: Any): Any = when (value) {
            is Map<*, *> -> {
                val fields = value as Map<String, Any?>
                if (Element.hasFormFields(fields)) fields
                else fields.mapNotNull { (key, entry) -> entry?.let { key to cleanLegacyValues(it) } }.toMap()
            }
            is List<*> -> value.mapNotNull { it?.let(::cleanLegacyValues) }
            else -> value
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): Variables {
            // Legacy hooks use the cleaned shape; form subtrees retain explicit nulls.
            // A null form option is malformed and must not become an absent/default option.
            val typed = cleanLegacyValues(json) as Map<String, Any?>
            fun frame(): FrameUI? {
                val raw = typed["frameUI"] ?: return null
                val tooltip = json.containsKey("tooltipConfig") || json.containsKey("positioning") ||
                    (json["frameUI"] as? Map<*, *>)?.containsKey("arrow") == true
                if (!tooltip) return FrameUI.fromJson(raw as Map<String, Any?>)
                return try { FrameUI.fromJson(raw as Map<String, Any?>) }
                catch (_: Exception) {
                    ai.gravityfield.gravity_sdk.utils.Logger.w("Tooltip", "Invalid tooltip frameUI ignored")
                    null
                }
            }
            return Variables(
                frameUI = frame(),
                elements = (typed["elements"] as? List<Map<String, Any?>>)?.map { Element.fromJson(it) },
                onLoad = if (typed["onLoad"] != null) ContentActionModel.fromJson(typed["onLoad"] as Map<String, Any?>) else null,
                onImpression = if (typed["onImpression"] != null) ContentActionModel.fromJson(typed["onImpression"] as Map<String, Any?>) else null,
                onVisibleImpression = if (typed["onVisibleImpression"] != null) ContentActionModel.fromJson(
                    typed["onVisibleImpression"] as Map<String, Any?>
                ) else null,
                onClose = if (typed["onClose"] != null) ContentActionModel.fromJson(typed["onClose"] as Map<String, Any?>) else null,
                raw = json,
            )
        }
    }
}
