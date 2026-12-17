package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign

/** Resolve an explicit target; null is never a root-content lookup. */
internal fun resolveStep(campaign: Campaign, step: Int?): CampaignContent? {
    if (step == null) return null
    return campaign.payload.asSequence().flatMap { it.contents.asSequence() }.firstOrNull { it.step == step }
}
