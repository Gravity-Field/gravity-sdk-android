package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.network.Campaign

sealed class ContentEngagement(val content: CampaignContent, val campaign: Campaign)

class ContentImpressionEngagement(
    content: CampaignContent,
    campaign: Campaign
) : ContentEngagement(content, campaign)

class ContentVisibleImpressionEngagement(
    content: CampaignContent,
    campaign: Campaign
) : ContentEngagement(content, campaign)

class ContentCloseEngagement(
    content: CampaignContent,
    campaign: Campaign
) : ContentEngagement(content, campaign)

/**
 * A click on content the app renders itself. Sends the URLs of the content's `click` event, or
 * nothing when the server sent no such event. Do not send it for content rendered by the SDK:
 * its buttons already track their actions, so the click would be counted twice.
 */
class ContentClickEngagement(
    content: CampaignContent,
    campaign: Campaign
) : ContentEngagement(content, campaign)
