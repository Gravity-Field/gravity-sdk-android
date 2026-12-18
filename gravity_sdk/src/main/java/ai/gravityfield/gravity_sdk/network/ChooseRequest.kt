package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.session.SessionManager
import kotlinx.serialization.json.*

internal data class ChooseIdentifier(val field: String, val value: String) {
    init { require(field == "selector" || field == "campaignId") }
}

/** JSON trees are immutable snapshots; object equality ignores insertion order, arrays retain order. */
internal data class ChooseRequest(
    val identifier: ChooseIdentifier,
    val item: JsonObject,
    val context: JsonElement,
    val options: JsonElement,
    val user: JsonElement,
    val identity: SessionManager.Request,
    val configuration: Long,
    val section: String,
    val apiKey: String,
    val device: JsonElement,
    val presentation: Boolean,
    val anchor: Boolean = false,
) {
    val groupKey: Any get() = listOf(configuration, section, apiKey, context, options, user, identity.customUser != null)
    val dedupKey: Any get() = listOf(groupKey, identifier, item, identity.generation)
}

/** Stable occurrence waves avoid ambiguous same-identifier echoes. */
internal fun <T> chooseWaves(requests: List<T>, identifier: (T) -> ChooseIdentifier): List<List<T>> {
    val occurrences = mutableMapOf<ChooseIdentifier, Int>()
    val waves = mutableListOf<MutableList<T>>()
    requests.forEach { request ->
        val id = identifier(request)
        val index = occurrences[id] ?: 0
        occurrences[id] = index + 1
        if (waves.size == index) waves += mutableListOf<T>()
        waves[index] += request
    }
    return waves
}

internal fun demuxChoose(response: ContentResponse, identifiers: List<ChooseIdentifier>): List<ContentResponse> {
    if (identifiers.size == 1) return listOf(response)
    return identifiers.map { id ->
        val match = if (id.field == "selector") response.data.firstOrNull { it.selector == id.value }
        else {
            fun Campaign.matches() = payload.any { it.campaignId == id.value }
            response.data.firstOrNull { it.selector == null && it.matches() }
                ?: response.data.firstOrNull { it.matches() }
        }
        ContentResponse(response.user, listOfNotNull(match))
    }
}

/** Batched callers own separate response units; one malformed campaign must not discard its neighbours. */
internal fun parseChooseBatchResponse(body: String): ContentResponse {
    val fields = org.json.JSONObject(body).toMap()
    @Suppress("UNCHECKED_CAST")
    val user = if (fields["user"] == null) null
        else ai.gravityfield.gravity_sdk.models.User.fromJson(fields["user"] as Map<String, Any?>)
    val data = fields["data"] ?: emptyList<Any?>()
    val campaigns = (data as List<*>).mapNotNull { entry ->
        parseResponseUnit("campaign") {
            @Suppress("UNCHECKED_CAST")
            Campaign.fromJson(entry as Map<String, Any?>)
        }
    }
    return ContentResponse(user, campaigns)
}

/** Keep every variation available for OPEN_STEP while making the requested root authoritative. */
internal fun ContentResponse.selectRequestedVariation(campaignId: String): ContentResponse {
    val selectedCampaign = data.firstOrNull { campaign -> campaign.payload.any { it.campaignId == campaignId } }
        ?: return this
    val selected = selectedCampaign.payload.first { it.campaignId == campaignId }
    val primary = selectedCampaign.copy(payload = listOf(selected) + selectedCampaign.payload.filter { it !== selected })
    return copy(data = listOf(primary) + data.filter { it !== selectedCampaign })
}
