package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.ElementType

/** Padding alone must not turn an unsupported or empty root into visible campaign content. */
internal fun CampaignContent.hasRenderableTooltipElements(): Boolean = variables?.elements.orEmpty().any { element ->
    when (element.type) {
        ElementType.TEXT, ElementType.IMAGE, ElementType.BUTTON, ElementType.WEBVIEW -> true
        ElementType.PRODUCTS_CONTAINER -> products?.slots?.isNotEmpty() == true
        ElementType.ITEMS_CONTAINER -> element.itemCard != null && items != null &&
            (items.isNotEmpty() || (element.style.size?.height ?: 0.0) > 0 || (element.style.rowSpacing ?: 0) > 0)
        ElementType.SPACER, ElementType.UNKNOWN, ElementType.TEXT_INPUT, ElementType.OPTION_SELECT -> false
    }
}
