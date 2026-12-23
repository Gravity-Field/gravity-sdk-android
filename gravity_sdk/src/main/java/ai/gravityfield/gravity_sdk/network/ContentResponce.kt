package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.CampaignVariation
import ai.gravityfield.gravity_sdk.models.User

data class ContentResponse(
    val user: User?,
    val data: List<Campaign>,
) {
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): ContentResponse {
            return ContentResponse(
                user = if (json["user"] != null) User.fromJson(json["user"] as Map<String, Any?>) else null,
                data = when (val data = json["data"]) {
                    null -> emptyList()
                    else -> (data as List<*>).mapNotNull { campaign ->
                        parseResponseUnit("campaign") { Campaign.fromJson(campaign as Map<String, Any?>) }
                    }
                }
            )
        }
    }
}

data class Campaign(
    val selector: String?,
    val payload: List<CampaignVariation>,
) {
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): Campaign {
            return Campaign(
                selector = json["selector"] as? String,
                payload = (json["payload"] as List<*>).mapNotNull { variation ->
                    parseResponseUnit("variation") {
                        CampaignVariation.fromJson(variation as Map<String, Any?>).also { it.hasSelector = json["selector"] != null }
                    }
                }
            )
        }
    }
}
