package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.CampaignContent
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
