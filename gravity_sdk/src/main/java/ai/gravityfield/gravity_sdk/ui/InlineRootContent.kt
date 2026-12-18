package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.ContentResponse

/** Numbered content is opened only by open_step; placements keep the first root. */
internal fun Campaign?.inlineRootContent(): CampaignContent? = this?.payload?.asSequence()
    ?.flatMap { it.contents.asSequence() }
    ?.firstOrNull { it.step == null }
    ?.takeIf { it.products == null || !it.products.slots.isNullOrEmpty() }

/** Coalesced network callers own distinct placement loads; cached/retained loads keep their copy. */
internal fun ContentResponse.preparingInlineVisibility(): ContentResponse = copy(
    data = data.map { campaign -> campaign.copy(payload = campaign.payload.map { variation ->
        variation.copy(contents = variation.contents.map { it.copy() })
    }) },
)

/** Register before load callbacks so a host can report the first visible impression there. */
internal fun ai.gravityfield.gravity_sdk.network.ContentResponse.registerInlineVisibleImpressions(list: Boolean = false, reset: Boolean = false) {
    val campaigns = if (list) data else data.take(1)
    campaigns.forEach { it.inlineRootContent()?.inlineVisibleImpression?.register(reset) }
}
