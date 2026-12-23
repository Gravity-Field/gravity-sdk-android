package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.Action
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CampaignVariation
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
 */
internal fun CampaignVariation.isEmptyOnPurpose(): Boolean {
    val content = contents.singleOrNull()?.takeIf { receivedContents == 1 && it.step == null } ?: return false
    val variables = content.variables ?: return false
    val elements = variables.raw["elements"]
    // The typed style drops an image of a wrong type.
    val image = listOf("frameUI", "container", "style", "backgroundImage")
        .fold<String, Any?>(variables.raw) { value, key -> (value as? Map<*, *>)?.get(key) }
    return content.deliveryMethod in WINDOW_METHODS &&
        (elements == null || (elements as? List<*>)?.isEmpty() == true) &&
        KNOWN_VARIABLES.containsAll(variables.raw.keys) &&
        content.products == null && content.items == null &&
        (variables.raw["frameUI"] == null || variables.frameUI != null) &&
        (image == null || (image as? String)?.isBlank() == true) &&
        content.events?.find { it.type == Action.VISIBLE_IMPRESSION }?.urls.orEmpty().any { it.isNotBlank() }
}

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
