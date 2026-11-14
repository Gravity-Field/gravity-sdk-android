package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.models.CampaignVariation
import ai.gravityfield.gravity_sdk.session.SessionManager
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChooseKeysTest {
    private val identity = SessionManager.Request(1, null, 0, User(uid = "u", ses = "s"))
    private val request = ChooseRequest(ChooseIdentifier("selector", "a"), Json.parseToJsonElement("""{"selector":"a","option":{"fields":["a","b"]}}""").jsonObject,
        Json.parseToJsonElement("""{"attributes":{"a":"1","b":"2"}}"""), JsonObject(emptyMap()),
        Json.parseToJsonElement("""{"uid":"u","ses":"s","attributes":{"a":"1"}}"""), identity,
        0, "section", "key", JsonNull, false)

    @Test fun identifierSettingsRulesAndEpochAffectDedupButNotCompatibility() {
        val changed = listOf(
            request.copy(identifier = ChooseIdentifier("campaignId", "a")),
            request.copy(item = Json.parseToJsonElement("""{"selector":"a","option":{"fields":["b","a"]}}""").jsonObject),
            request.copy(item = JsonObject(request.item + ("rules" to JsonArray(emptyList())))),
            request.copy(identity = identity.copy(generation = 2)),
        )
        changed.forEach { assertNotEquals(request.dedupKey, it.dedupKey); assertEquals(request.groupKey, it.groupKey) }
    }

    @Test fun userContextOptionsAndProvenanceAffectBothKeys() {
        val changed = listOf(
            request.copy(context = Json.parseToJsonElement("""{"location":"other"}""")),
            request.copy(options = Json.parseToJsonElement("""{"isImplicitImpression":false}""")),
            request.copy(user = Json.parseToJsonElement("""{"uid":"u","ses":"s","attributes":{"a":"2"}}""")),
            request.copy(identity = identity.copy(customUser = identity.knownUser)),
            request.copy(configuration = 2),
        )
        changed.forEach { assertNotEquals(request.dedupKey, it.dedupKey); assertNotEquals(request.groupKey, it.groupKey) }
    }

    @Test fun demuxPrefersFirstDirectAnswerAndRetainsWholeCampaignAndSharedUser() {
        fun payload(id: String, experience: String) = CampaignVariation(id, experience, "v", "d", emptyList())
        val selector = Campaign("a", listOf(payload("wanted", "selector")))
        val direct = Campaign(null, listOf(payload("other", "sibling"), payload("wanted", "first")))
        val later = Campaign(null, listOf(payload("wanted", "later")))
        val user = User(uid = "u", ses = "s")
        val response = ContentResponse(user, listOf(selector, direct, later))
        val answers = demuxChoose(response, listOf(ChooseIdentifier("selector", "a"), ChooseIdentifier("campaignId", "wanted"), ChooseIdentifier("selector", "missing")))
        assertSame(selector, answers[0].data.single())
        assertSame(direct, answers[1].data.single())
        assertTrue(answers[2].data.isEmpty())
        answers.forEach { assertSame(user, it.user) }
        assertSame(response, demuxChoose(response, listOf(ChooseIdentifier("selector", "un-echoed"))).single())
    }

    @Test fun recursiveObjectsIgnoreInsertionOrderAndListsPreserveIt() {
        val reordered = request.copy(context = Json.parseToJsonElement("""{"attributes":{"b":"2","a":"1"}}"""))
        assertEquals(request.dedupKey, reordered.dedupKey)
        assertNotEquals(request.copy(context = Json.parseToJsonElement("""{"data":["a","b"]}""")).dedupKey,
            request.copy(context = Json.parseToJsonElement("""{"data":["b","a"]}""")).dedupKey)
    }
}
