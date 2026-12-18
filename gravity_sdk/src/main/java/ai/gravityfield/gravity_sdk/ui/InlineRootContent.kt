package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.network.Campaign

/** Numbered content is opened only by open_step; placements keep the first root. */
internal fun Campaign?.inlineRootContent(): CampaignContent? = this?.payload?.asSequence()
    ?.flatMap { it.contents.asSequence() }
    ?.firstOrNull { it.step == null }
    ?.takeIf { it.products == null || !it.products.slots.isNullOrEmpty() }
