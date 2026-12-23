package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.network.parseResponseUnit

data class CampaignContent(
    val contentId: String,
    val templateSystemName: TemplateSystemName?,
    val deliveryMethod: DeliveryMethod,
    val contentType: String,
    val step: Int?,
    val variables: Variables?,
    val products: Products?,
    val items: List<Item>?,
    val custom: CustomModel?,
    val events: List<Event>?,
) {
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var placeholderId: String? = null

    /** `deliveryMethod` arrived as an empty string, and there is no `placeholderId`, not even a damaged one. */
    internal var hasNoPlace = false
        private set

    internal val inlineVisibleImpression = ai.gravityfield.gravity_sdk.models.internal.InlineVisibleImpressionClaim()

    /**
     * Raw `variables` object of this content, including keys with no typed
     * counterpart in [Variables]. Empty when the content has no variables.
     */
    val rawVariables: Map<String, Any?>
        get() = variables?.raw ?: emptyMap()

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): CampaignContent {
            return CampaignContent(
                contentId = json["contentId"] as String,
                templateSystemName = if (json["templateSystemName"] != null) TemplateSystemName.fromString(
                    json["templateSystemName"] as String
                ) else null,
                deliveryMethod = DeliveryMethod.fromString(json["deliveryMethod"] as? String),
                contentType = json["contentType"] as String,
                step = (json["step"] as? Number)?.toInt(),
                variables = if (json["variables"] != null) Variables.fromJson(json["variables"] as Map<String, Any?>) else null,
                products = if (json["products"] != null) Products.fromJson(json["products"] as Map<String, Any?>) else null,
                items = if (json["items"] == null) null else {
                    parseResponseUnit("items") { json["items"] as List<*> }.orEmpty().mapNotNull { item ->
                        parseResponseUnit("item") { Item.fromJson(item as Map<String, Any?>) }
                    }
                },
                custom = if (json["custom"] != null) CustomModel.fromJson(json["custom"] as Map<String, Any?>) else null,
                events = parseEventEntries(json["events"], Event::fromJson)
            ).also { content ->
                content.placeholderId = json["placeholderId"] as? String
                content.hasNoPlace = json["deliveryMethod"] == "" && json["placeholderId"] == null
                if (content.deliveryMethod == DeliveryMethod.SNACK_BAR) {
                    content.variables?.frameUI?.invalidSnackbarDurationType?.let { type ->
                        Logger.e("FrameUI", "Invalid snackbar duration ($type) for content ${content.contentId}; using 4 s", sendToBack = true)
                    }
                }
            }
        }
    }
}

data class ContentActionModel(val action: Action) {
    companion object {
        fun fromJson(json: Map<String, Any?>): ContentActionModel {
            return ContentActionModel(
                action = Action.fromString(json["action"] as String)
            )
        }
    }
}
