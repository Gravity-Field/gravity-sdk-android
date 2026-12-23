package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.Action
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CampaignVariation
import ai.gravityfield.gravity_sdk.models.CustomModel
import ai.gravityfield.gravity_sdk.models.DeliveryMethod
import ai.gravityfield.gravity_sdk.models.ElementType

internal fun CampaignContent.hasInAppElementsBeforePreparation(preparationConfigured: Boolean): Boolean =
    if (preparationConfigured) !variables?.elements.isNullOrEmpty() || drawsBackgroundImage()
    else hasRenderableInAppElements()

internal fun CampaignContent.hasRenderableInAppElements(): Boolean =
    if (deliveryMethod == DeliveryMethod.TOOLTIP) hasRenderableTooltipElements()
    else drawsBackgroundImage() || variables?.elements.orEmpty().any {
        it.type != ElementType.UNKNOWN && (it.type != ElementType.PRODUCTS_CONTAINER || products?.slots?.isNotEmpty() == true)
    }

private val WINDOW_METHODS =
    setOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.FULL_SCREEN, DeliveryMethod.SNACK_BAR)
private val KNOWN_VARIABLES = setOf(
    "frameUI", "elements", "onLoad", "onImpression", "onVisibleImpression", "onClose", "tooltipConfig", "positioning",
)

/**
 * The server left this variation empty on purpose, as for an A/B control group: nothing to show,
 * but its visible impression counts. Raw variables tell it from damaged or host-drawn content.
 * The server drops empty variables, and the delivery method too when the group has no chosen type.
 */
internal fun CampaignVariation.isEmptyOnPurpose(): Boolean {
    val content = contents.singleOrNull()?.takeIf { receivedContents == 1 && it.step == null } ?: return false
    val withoutVariables = content.variables == null
    if (withoutVariables && content.custom?.isEmpty() == false) return false
    val variables = content.rawVariables
    val elements = variables["elements"]
    // The typed style drops an image of a wrong type.
    val image = listOf("frameUI", "container", "style", "backgroundImage")
        .fold<String, Any?>(variables) { value, key -> (value as? Map<*, *>)?.get(key) }
    return (content.deliveryMethod in WINDOW_METHODS || withoutVariables && content.hasNoPlace && !hasSelector) &&
        (elements == null || (elements as? List<*>)?.isEmpty() == true) &&
        KNOWN_VARIABLES.containsAll(variables.keys) &&
        content.products == null && content.items == null &&
        (variables["frameUI"] == null || content.variables?.frameUI != null) &&
        (image == null || (image as? String)?.isBlank() == true) &&
        content.events?.find { it.type == Action.VISIBLE_IMPRESSION }?.urls.orEmpty().any { it.isNotBlank() }
}

/** No text for the host app to draw from: none, blank or an empty JSON object. */
private fun CustomModel.isEmpty(): Boolean = !damaged && json.orEmpty().filterNot { it.isWhitespace() } in setOf("", "{}")

/** A picture needs a vertical viewport in content-sized windows. */
private fun CampaignContent.drawsBackgroundImage(): Boolean {
    val style = variables?.frameUI?.container?.style ?: return false
    if (style.backgroundImage.isNullOrBlank()) return false
    return when (deliveryMethod) {
        DeliveryMethod.FULL_SCREEN -> true
        DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET ->
            !variables?.elements.isNullOrEmpty() || (style.padding?.top ?: 0.0) + (style.padding?.bottom ?: 0.0) > 0
        else -> false
    }
}
