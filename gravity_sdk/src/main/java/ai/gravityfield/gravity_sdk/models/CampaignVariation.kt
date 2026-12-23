package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.network.parseResponseUnit

data class CampaignVariation(
    val campaignId: String,
    val experienceId: String,
    val variationId: String,
    val decisionId: String,
    val contents: List<CampaignContent>
) {
    /** Entries of `contents` in the answer, including malformed ones that [contents] leaves out. */
    internal var receivedContents = contents.size
        private set

    /** The campaign of this answer has a `selector`, even a damaged one. */
    internal var hasSelector = false

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): CampaignVariation {
            val received = json["contents"] as List<*>
            return CampaignVariation(
                campaignId = json["campaignId"] as String,
                experienceId = json["experienceId"] as String,
                variationId = json["variationId"] as String,
                decisionId = json["decisionId"] as String,
                contents = received.mapNotNull { content ->
                    parseResponseUnit("content") {
                        CampaignContent.fromJson(content as Map<String, Any?>)
                    }
                }
            ).also { it.receivedContents = received.size }
        }
    }
}
