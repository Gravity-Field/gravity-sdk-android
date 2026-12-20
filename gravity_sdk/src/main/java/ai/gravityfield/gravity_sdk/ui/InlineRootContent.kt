package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.ContentResponse

/** Numbered content is opened only by open_step; single placements keep the first root. */
internal fun Campaign?.inlineRootContent(placeholderId: String? = null): CampaignContent? = this?.payload?.asSequence()
    ?.flatMap { it.contents.asSequence() }
    ?.firstOrNull { it.step == null && it.placeholderId == placeholderId }
    ?.takeIf { it.isInlineContentValid() }

internal fun Campaign.inlineListRootContents(): List<CampaignContent> = payload
    .flatMap { it.contents }
    .filter { it.step == null && it.isInlineContentValid() }

private fun CampaignContent.isInlineContentValid() = products == null || !products.slots.isNullOrEmpty()

/** Coalesced network callers own distinct placement loads; cached/retained loads keep their copy. */
internal fun ContentResponse.preparingInlineVisibility(): ContentResponse = copy(
    data = data.map { campaign -> campaign.copy(payload = campaign.payload.map { variation ->
        variation.copy(contents = variation.contents.map { content ->
            content.copy().also { it.placeholderId = content.placeholderId }
        })
    }) },
)

/** Register before load callbacks so a host can report the first visible impression there. */
internal fun ai.gravityfield.gravity_sdk.network.ContentResponse.registerInlineVisibleImpressions(list: Boolean = false, reset: Boolean = false, placeholderId: String? = null) {
    val contents = if (list) data.flatMap { it.inlineListRootContents() }
        else listOfNotNull(data.firstOrNull().inlineRootContent(placeholderId))
    contents.forEach { it.inlineVisibleImpression.register(reset) }
}
