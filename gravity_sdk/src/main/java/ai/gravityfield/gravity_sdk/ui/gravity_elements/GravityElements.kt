package ai.gravityfield.gravity_sdk.ui.gravity_elements

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.models.ElementType
import ai.gravityfield.gravity_sdk.models.Item
import ai.gravityfield.gravity_sdk.models.OnClickModel
import ai.gravityfield.gravity_sdk.models.ProductContainerType
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.ItemsRow
import ai.gravityfield.gravity_sdk.ui.ProductsGrid
import ai.gravityfield.gravity_sdk.ui.ProductsRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import ai.gravityfield.gravity_sdk.models.Action
import androidx.compose.ui.Modifier

@Composable
internal fun ColumnScope.GravityElements(
    content: CampaignContent,
    campaign: Campaign,
    onClickCallback: (model: OnClickModel) -> Unit,
    item: Item? = null,
) {
    val elements = content.variables?.elements
    val products = content.products

    val supportedHost = content.deliveryMethod in listOf(ai.gravityfield.gravity_sdk.models.DeliveryMethod.MODAL,ai.gravityfield.gravity_sdk.models.DeliveryMethod.BOTTOM_SHEET,ai.gravityfield.gravity_sdk.models.DeliveryMethod.FULL_SCREEN)
    val session = LocalFormSession.current.takeIf { supportedHost }
    androidx.compose.runtime.LaunchedEffect(content,session) {
        if(session == null && ai.gravityfield.gravity_sdk.forms.FormSession.containsForms(content)) ai.gravityfield.gravity_sdk.utils.Logger.i("Forms","Forms are unsupported in this delivery method")
    }
    elements?.forEach { element ->
        val shown = if(!supportedHost) true else session?.visible(element) ?: element.visibleWhen?.matches(emptyMap()) ?: true
        @Composable fun render() {
        val it = element
        when (it.type) {
            ElementType.IMAGE -> GravityImage(it, onClickCallback, item)
            ElementType.TEXT -> GravityText(it, onClickCallback, item)
            ElementType.BUTTON -> {
                val action=it.onClick?.action
                val enabled=when {
                    session == null -> action != Action.SUBMIT_FORM
                    action == Action.CLOSE || action == Action.CANCEL -> true
                    session.finished || session.owner !== LocalFormOwner.current -> false
                    action == Action.SUBMIT_FORM -> session.valid(elements.orEmpty())
                    else -> true
                }
                GravityButton(it,onClickCallback,item,enabled=enabled)
            }
            ElementType.WEBVIEW -> GravityWebview(it)
            ElementType.SPACER -> Spacer(modifier = (it.style.weight ?: 1f).takeIf { weight -> weight.isFinite() && weight > 0f }?.let { weight -> Modifier.weight(weight) } ?: Modifier)
            ElementType.PRODUCTS_CONTAINER -> {
                // No products: neither a row nor a grid takes space, as on iOS/Flutter.
                val slots = products?.slots
                if (!slots.isNullOrEmpty()) {
                    when (it.style.productContainerType ?: ProductContainerType.ROW) {
                        ProductContainerType.ROW ->
                            ProductsRow(it, slots, content, campaign)

                        ProductContainerType.GRID ->
                            ProductsGrid(it, slots, content, campaign)
                    }
                }
            }

            ElementType.ITEMS_CONTAINER -> {
                val items = content.items
                if (items != null) {
                    ItemsRow(it, items, onClickCallback)
                }
            }

            ElementType.TEXT_INPUT -> if(session != null) GravityTextInput(it,session)
            ElementType.OPTION_SELECT -> if(session != null) GravityRating(it,session,onClickCallback)
            ElementType.UNKNOWN -> {}
        }
        }
        if(element.visibleWhen == null) render()
        else if(element.type == ElementType.BUTTON) { if(shown) render() }
        else AnimatedVisibility(shown, enter=fadeIn(tween(250))+expandVertically(tween(250)),exit=fadeOut(tween(250))+shrinkVertically(tween(250))) { render() }
    }
}


@Composable
internal fun ColumnScope.GravityElementsInCard(
    elements: List<Element>,
    onClickCallback: (model: OnClickModel) -> Unit,
    item: Item,
) {
    val itemClick: (OnClickModel) -> Unit = { onClickCallback(it.copy(itemId=item.id)) }
    elements.forEach {
        when (it.type) {
            ElementType.IMAGE -> GravityImage(it, itemClick, item)
            ElementType.TEXT -> GravityText(it, itemClick, item)
            ElementType.BUTTON -> GravityButton(it, itemClick, item, enabled=it.onClick?.action != Action.SUBMIT_FORM)
            ElementType.WEBVIEW -> GravityWebview(it)
            ElementType.SPACER -> Spacer(modifier = (it.style.weight ?: 1f).takeIf { weight -> weight.isFinite() && weight > 0f }?.let { weight -> Modifier.weight(weight) } ?: Modifier)
            else -> {}
        }
    }
}
