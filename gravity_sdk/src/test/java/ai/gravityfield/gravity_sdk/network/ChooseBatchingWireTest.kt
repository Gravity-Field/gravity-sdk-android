package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.session.*
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ChooseBatchingWireTest {
    internal class Store(var uid: String? = null) : UserIdStorage {
        override fun read() = uid
        override fun write(uid: String) { this.uid = uid }
        override fun remove() { uid = null }
    }
    private val page = PageContext(ContextType.OTHER, emptyList(), "/wire")
    private val response = """{"user":{"uid":"server","ses":"session"},"data":[]}"""
    @get:Rule val sdkConfiguration = SdkConfigurationRule()
    @Before fun setup() { SdkConfiguration.update { it.copy(errorReportingEnabled = false) } }

    internal class Harness(val scope: TestScope, initialSection: String = "section", initialDevice: Device = Device("ua", "device", null, null), val handler: suspend (JSONObject) -> Pair<Int, String>) : AutoCloseable {
        var section = initialSection
        var endpoint = "https://local.test"
        var apiKey = "key"
        var device = initialDevice
        var onSectionRead: (() -> Unit)? = null
        val requests = CopyOnWriteArrayList<io.ktor.client.request.HttpRequestData>()
        val store = Store()
        val sessions = SessionManager(store)
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val client = HttpClient(MockEngine(MockEngineConfig().apply {
            dispatcher = UnconfinedTestDispatcher(scope.testScheduler)
            addHandler { request ->
                requests += request
                val body = JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
                bodies += body
                val (status, text) = handler(body)
                respond(text, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
            }
        })) {
            defaultRequest { contentType(ContentType.Application.Json) }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
        }
        val repo = GravityRepository(sessions, client, { section.also { onSectionRead?.invoke() } }, { device },
            { endpoint }, chooseScope = scope.backgroundScope, apiKey = { apiKey }, contextAttributes = { mapOf("sdk_version" to "fixture") })
        suspend fun warm(user: User = User(uid = "warm", ses = "warm-session")) { sessions.execute(sessions.snapshot(), { it }) { user } }
        suspend fun fetch(selector: String, settings: ContentSettings = ContentSettings(), context: PageContext = PageContext(ContextType.OTHER, emptyList(), "/wire"), presentation: Boolean = false) =
            repo.chooseBySelector(selector, Options(), settings, pageContext = context, presentation = presentation)
        override fun close() { repo.invalidateChooseInstance(); client.close() }
    }

    @Test fun perCallRulesReachBatchItemsAndParticipateInDedup() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            suspend fun fetch(id: String, rule: Int) = h.repo.chooseBySelector(id, Options(), ContentSettings(),
                pageContext = page, rules = listOf(RtRule("filter", emptyList(), id = rule)))
            val a = async { fetch("a", 7) }
            val duplicate = async { fetch("a", 7) }
            val different = async { fetch("a", 9) }
            val b = async { fetch("b", 11) }
            a.await(); duplicate.await(); different.await(); b.await()
            assertEquals(2, h.bodies.size)
            assertEquals(listOf(1, 2), h.bodies.map { it.getJSONArray("data").length() }.sorted())
            val items = h.bodies.flatMap { body ->
                val data = body.getJSONArray("data")
                (0 until data.length()).map { data.getJSONObject(it) }
            }
            assertEquals(listOf(7, 9, 11), items.map { it.getJSONArray("rules").getJSONObject(0).getInt("id") }.sorted())
            assertEquals(2, items.count { it.getString("selector") == "a" })
        }
    }

    @Test fun malformedBatchCampaignDoesNotFailAnotherRequestsAnswer() = runTest {
        val answer = """{"user":{"uid":"server","ses":"session"},"data":[{"selector":"a","payload":false},{"selector":"b","payload":[{"campaignId":"good","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"kept","contentType":"native"}]}]}]}"""
        Harness(this) { 200 to answer }.use { h ->
            h.warm()
            val a = async { h.fetch("a") }
            val b = async { h.fetch("b") }
            val first = a.await()
            val second = b.await()
            assertNotNull(second)
            assertEquals("kept", second!!.data.single().payload.single().contents.single().contentId)
            assertNotNull(first)
            assertTrue(first!!.data.isEmpty())
            assertEquals(1, h.bodies.size)
        }
    }

    @Test fun malformedNestedUnitsKeepValidSiblingsAndNeighbouringBatchAnswers() = runTest {
        val answer = """{"user":{"uid":"server","ses":"session"},"data":[{"selector":"a","payload":[false,{"campaignId":"a","experienceId":"e","variationId":"v","decisionId":"d","contents":[false,{"contentId":"also-kept","contentType":"native"}]}]},{"selector":"b","payload":[{"campaignId":"good","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"kept","contentType":"native"}]}]}]}"""
        Harness(this) { 200 to answer }.use { h ->
            h.warm()
            val a = async { h.fetch("a") }
            val b = async { h.fetch("b") }
            val first = a.await()
            val second = b.await()
            assertNotNull(second)
            assertEquals("kept", second!!.data.single().payload.single().contents.single().contentId)
            assertNotNull(first)
            assertEquals("also-kept", first!!.data.single().payload.single().contents.single().contentId)
            assertEquals(1, h.bodies.size)
        }
    }

    @Test fun batchedCredentialsAreCapturedBeforeWindowAndRouteAtSend() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            val request = async { h.fetch("a") }
            runCurrent(); advanceTimeBy(5)
            h.section = "replacement-section"; h.apiKey = "replacement-key"; h.endpoint = "https://replacement.test"
            request.await()
            assertEquals("section", h.bodies.single().getString("sec"))
            assertEquals("Bearer key", h.requests.single().headers[HttpHeaders.Authorization])
            assertEquals("replacement.test", h.requests.single().url.host)
        }
    }

    @Test fun replacementBetweenCredentialReadsCannotSendMixedConfiguration() = runTest {
        for (kind in listOf("selector", "campaign", "group", "batched-selector", "batched-campaign")) {
            Harness(this) { 200 to response }.use { h ->
                h.sessions.setUser("custom", "s")
                h.onSectionRead = {
                    h.onSectionRead = null
                    h.repo.beginChooseInstanceReplacement()
                    h.section = "new-section"; h.apiKey = "new-key"; h.endpoint = "https://new.test"
                    h.sessions.initialize()
                    h.repo.completeChooseInstanceReplacement()
                }
                val result = when (kind) {
                    "selector" -> h.repo.chooseBySelectorWithDetails("a", Options(), ContentSettings(), pageContext = page)
                    "campaign" -> h.repo.chooseByCampaignIdWithDetails("a", Options(), ContentSettings(), pageContext = page)
                    "group" -> h.repo.chooseByGroup("a", Options(), ContentSettings(), pageContext = page)
                    "batched-selector" -> h.repo.chooseBySelector("a", Options(), ContentSettings(), pageContext = page)
                    else -> h.repo.chooseByCampaignId("a", Options(), ContentSettings(), pageContext = page)
                }
                assertNull(result)
                assertTrue("$kind must not combine old section with replacement key/endpoint", h.bodies.isEmpty())
            }
        }
    }

    @Test fun readerStartedDuringReplacementCannotSendBatchedMixedCredentials() = runTest {
        for (kind in listOf("batched-selector", "batched-campaign")) {
            assertReaderStartedDuringReplacementCannotSend(kind)
        }
    }

    @Test fun readerStartedDuringReplacementCannotSendRawMixedCredentials() = runTest {
        for (kind in listOf("selector", "campaign", "group")) {
            assertReaderStartedDuringReplacementCannotSend(kind)
        }
    }

    private suspend fun TestScope.assertReaderStartedDuringReplacementCannotSend(kind: String) {
        Harness(this) { 200 to response }.use { h ->
            h.sessions.setUser("custom", "s")
            h.repo.beginChooseInstanceReplacement()
            h.onSectionRead = {
                h.onSectionRead = null
                h.section = "new-section"; h.apiKey = "new-key"; h.endpoint = "https://new.test"
                h.sessions.initialize()
                h.repo.completeChooseInstanceReplacement()
            }
            val result = when (kind) {
                "selector" -> h.repo.chooseBySelectorWithDetails("a", Options(), ContentSettings(), pageContext = page)
                "campaign" -> h.repo.chooseByCampaignIdWithDetails("a", Options(), ContentSettings(), pageContext = page)
                "group" -> h.repo.chooseByGroup("a", Options(), ContentSettings(), pageContext = page)
                "batched-selector" -> h.repo.chooseBySelector("a", Options(), ContentSettings(), pageContext = page)
                else -> h.repo.chooseByCampaignId("a", Options(), ContentSettings(), pageContext = page)
            }
            advanceTimeBy(10); runCurrent()
            assertNull(result)
            assertTrue("$kind started during replacement must not POST mixed credentials", h.bodies.isEmpty())
            assertNull(h.store.uid)
        }
    }

    @Test fun rawCredentialsAreCapturedBeforeSessionGateAndRouteAtSend() = runTest {
        for (kind in listOf("selector", "campaign", "group")) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            Harness(this) { body ->
                if (body.has("type")) { entered.complete(Unit); release.await() }
                200 to """{"user":{"uid":"u","ses":"s"},"campaigns":[],"data":[]}"""
            }.use { h ->
                val initializer = async { h.repo.visit(page, Options(), h.sessions.snapshot()) }
                entered.await()
                val raw = async { when (kind) {
                    "selector" -> h.repo.chooseBySelectorWithDetails("a", Options(), ContentSettings(), pageContext = page)
                    "campaign" -> h.repo.chooseByCampaignIdWithDetails("a", Options(), ContentSettings(), pageContext = page)
                    else -> h.repo.chooseByGroup("a", Options(), ContentSettings(), pageContext = page)
                } }
                runCurrent()
                h.section = "replacement-section"; h.apiKey = "replacement-key"; h.endpoint = "https://replacement.test"
                release.complete(Unit); initializer.await(); assertNotNull(raw.await())
                val choose = h.requests.single { it.url.encodedPath.endsWith("/choose") }
                val body = h.bodies.single { it.has("data") }
                assertEquals("section", body.getString("sec"))
                assertEquals("Bearer key", choose.headers[HttpHeaders.Authorization])
                assertEquals("replacement.test", choose.url.host)
            }
        }
    }

    @Test fun overlappingReplacementsKeepChooseAdmissionClosedUntilBothFinish() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.sessions.setUser("custom", "s")
            h.repo.beginChooseInstanceReplacement(); h.repo.beginChooseInstanceReplacement()
            h.repo.completeChooseInstanceReplacement()
            assertNull(h.fetch("still-replacing"))
            assertNull(h.repo.chooseBySelectorWithDetails("raw", Options(), ContentSettings(), pageContext = page))
            assertTrue(h.bodies.isEmpty())
            h.repo.completeChooseInstanceReplacement()
            assertNotNull(h.fetch("ready"))
            assertEquals(1, h.bodies.size)
        }
    }

    @Test fun rawCallsParkedBeforeInstanceReplacementCannotPostButSentInitializerAdopts() = runTest {
        for (kind in listOf("selector", "campaign", "group")) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            Harness(this) { body ->
                if (body.has("type")) { entered.complete(Unit); release.await() }
                200 to """{"user":{"uid":"obsolete","ses":"obsolete-session"},"campaigns":[],"data":[]}"""
            }.use { h ->
                val initializer = async { h.repo.visit(page, Options(), h.sessions.snapshot()) }
                entered.await()
                val captured = h.sessions.snapshot()
                val raw = async { when (kind) {
                    "selector" -> h.repo.chooseBySelectorWithDetails("a", Options(), ContentSettings(), captured, page)
                    "campaign" -> h.repo.chooseByCampaignIdWithDetails("a", Options(), ContentSettings(), captured, page)
                    else -> h.repo.chooseByGroup("a", Options(), ContentSettings(), captured, page)
                } }
                runCurrent(); assertEquals(1, h.bodies.size)
                h.repo.invalidateChooseInstance(); h.sessions.initialize()
                runCurrent(); assertNull(h.store.uid); assertNull(h.sessions.cachedUser().ses)
                release.complete(Unit); initializer.await()
                assertNull(raw.await())
                assertEquals("Old raw callers must not POST after instance replacement", 1, h.bodies.size)
                assertEquals("obsolete", h.store.uid)
                assertEquals("obsolete-session", h.sessions.cachedUser().ses)
            }
        }
    }

    @Test fun rawResponseReturningAfterCallerCancellationCannotAdopt() = runTest {
        Harness(this) { 200 to response }.use { h ->
            val heard = mutableListOf<String?>()
            h.sessions.setUserIdListener { heard += it }
            var returnedResponse = false
            val caller = launch {
                // Raw choose uses sendSnapshot=true, without the batched-wave cancellation guard.
                h.sessions.execute(h.sessions.snapshot(), { it.data.user }, sendSnapshot = true) {
                    val raw = parseContentResponse(response)
                    currentCoroutineContext().job.cancel()
                    returnedResponse = true
                    raw
                }
            }
            caller.join()
            assertTrue(returnedResponse); assertTrue(caller.isCancelled)
            assertNull(h.store.uid); assertNull(h.sessions.cachedUser().ses); assertTrue(heard.isEmpty())
        }
    }

    /** Like Flutter: a raw call that went stale while parked goes with the session it waited for. */
    @Test fun rawCallsStaleBeforeLeasePostWithTheOpenedSessionWithoutAdoption() = runTest {
        for (kind in listOf("selector", "campaign", "group")) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            Harness(this) { body ->
                if (body.has("type")) { entered.complete(Unit); release.await() }
                200 to """{"user":{"uid":"assigned","ses":"assigned-session"},"campaigns":[],"data":[]}"""
            }.use { h ->
                val heard = mutableListOf<String?>()
                h.sessions.setUserIdListener { heard += it }
                val initializer = async { h.repo.visit(page, Options(), h.sessions.snapshot()) }
                entered.await()
                val captured = h.sessions.snapshot()
                val raw = async { when (kind) {
                    "selector" -> h.repo.chooseBySelectorWithDetails("a", Options(), ContentSettings(), captured, page)
                    "campaign" -> h.repo.chooseByCampaignIdWithDetails("a", Options(), ContentSettings(), captured, page)
                    else -> h.repo.chooseByGroup("a", Options(), ContentSettings(), captured, page)
                } }
                runCurrent(); assertEquals(1, h.bodies.size)
                h.sessions.setUser("custom", "custom-session")
                h.section = "new-section"; h.apiKey = "new-key"; h.endpoint = "https://new.test"
                runCurrent()
                assertEquals("The stale raw call waits for the session being opened", 1, h.bodies.size)
                release.complete(Unit); initializer.await()
                assertNull(raw.await())
                assertEquals("An independent raw call still POSTs after its lease became stale", 2, h.bodies.size)
                val user = h.bodies.last().getJSONObject("user")
                assertEquals("assigned", user.getString("uid")); assertEquals("assigned-session", user.getString("ses"))
                assertFalse(user.has("custom"))
                assertEquals("section", h.bodies.last().getString("sec"))
                assertEquals("Bearer key", h.requests.last().headers[HttpHeaders.Authorization])
                assertEquals("The route is read when the request is sent", "new.test", h.requests.last().url.host)
                assertEquals("Already in-flight visit adoption retains its existing behavior", "assigned", h.store.uid)
                assertEquals("Only the visit adopted", listOf<String?>("assigned"), heard)
            }
        }
    }

    @Test fun postFirstSentAfterSetUserCannotAdoptAnonymousResponse() = runTest {
        Harness(this) { 200 to response }.use { h ->
            val pending = async { h.fetch("a") }
            runCurrent(); advanceTimeBy(5); h.sessions.setUser("custom", "custom-ses")
            assertNotNull(pending.await())
            assertEquals(1, h.bodies.size)
            assertTrue(h.bodies.single().getJSONObject("user").isNull("uid"))
            assertNull(h.store.uid); assertNull(h.sessions.cachedUser().ses)
        }
    }

    @Test fun coldWavesAdoptBeforeNextPostAndWarmWavesOverlap() = runTest {
        for (warm in listOf(false, true)) {
            val entered = Channel<Unit>(Channel.UNLIMITED)
            val release = CompletableDeferred<Unit>()
            Harness(this) { entered.send(Unit); release.await(); 200 to response }.use { h ->
                if (warm) h.warm()
                val first = async { h.fetch("a") }
                val second = async { h.fetch("a", ContentSettings(skusOnly = true)) }
                entered.receive()
                if (warm) entered.receive()
                runCurrent()
                assertEquals(if (warm) 2 else 1, h.bodies.size)
                release.complete(Unit)
                first.await(); second.await()
                assertEquals(2, h.bodies.size)
                if (!warm) {
                    assertFalse(h.bodies[0].getJSONArray("data").getJSONObject(0).getJSONObject("option").getBoolean("skusOnly"))
                    assertTrue(h.bodies[1].getJSONArray("data").getJSONObject(0).getJSONObject("option").getBoolean("skusOnly"))
                    assertTrue(h.bodies[0].getJSONObject("user").isNull("ses"))
                    assertEquals("session", h.bodies[1].getJSONObject("user").getString("ses"))
                }
            }
        }
    }

    @Test fun failedWaveFailsEveryWaiterInItsExecutorGroup() = runTest {
        Harness(this) { body ->
            val item = body.getJSONArray("data").getJSONObject(0)
            (if (item.getJSONObject("option").getBoolean("skusOnly")) 500 else 200) to response
        }.use { h ->
            h.warm()
            val a = async { h.fetch("a") }
            val b = async { h.fetch("a", ContentSettings(skusOnly = true)) }
            assertNull(a.await()); assertNull(b.await())
        }
    }

    @Test fun coldOwnerFailureReleasesOtherEnvelopeAndStandaloneVisit() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Harness(this) { body ->
            if (body.has("data") && body.getJSONArray("data").getJSONObject(0).optString("selector") == "bad") {
                entered.complete(Unit); release.await(); 500 to response
            } else 200 to response.replace("\"data\":[]", "\"data\":[],\"campaigns\":[]")
        }.use { h ->
            val bad = async { h.fetch("bad") }
            entered.await()
            val other = async { h.fetch("other", context = page.copy(location = "/different")) }
            val visit = async { h.repo.visit(page, Options(), h.sessions.snapshot()) }
            runCurrent(); assertEquals(1, h.bodies.size)
            release.complete(Unit)
            assertNull(bad.await()); assertNotNull(other.await()); assertNotNull(visit.await())
            assertEquals("server", h.store.uid)
            assertEquals(3, h.bodies.size)
        }
    }

    @Test fun publicResetInvalidatesOnlyPresentationAndKeepsIndependentCapturedOwner() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            val presentation = async { h.fetch("same", presentation = true) }
            val independent = async { h.fetch("same") }
            runCurrent(); advanceTimeBy(5)
            h.repo.invalidateChoosePresentation()
            h.sessions.resetUser()
            assertNull(presentation.await())
            assertNotNull(independent.await())
            assertEquals(1, h.bodies.size)
            assertEquals("warm", h.bodies.single().getJSONObject("user").getString("uid"))
            assertNull(h.store.uid); assertNull(h.sessions.cachedUser().ses)
        }
    }

    @Test fun cancellationOfSharedCallerDoesNotCancelSiblingAndAllCancelledCannotAdopt() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Harness(this) { entered.complete(Unit); release.await(); 200 to response }.use { h ->
            val cancelled = async { h.fetch("same") }
            val survivor = async { h.fetch("same") }
            runCurrent(); cancelled.cancelAndJoin()
            entered.await(); release.complete(Unit)
            assertNotNull(survivor.await()); assertEquals(1, h.bodies.size)
            assertEquals("server", h.store.uid)
        }
        val started = CompletableDeferred<Unit>()
        val transportCancelled = CompletableDeferred<Unit>()
        Harness(this) {
            started.complete(Unit)
            try { awaitCancellation() } finally { transportCancelled.complete(Unit) }
        }.use { h ->
            val only = async { h.fetch("only") }
            started.await(); only.cancelAndJoin(); transportCancelled.await()
            assertNull(h.store.uid)
        }
    }

    @Test fun replacementInstanceHidesRawDetailsButKeepsSentServerIdentity() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Harness(this) { entered.complete(Unit); release.await(); 200 to response }.use { h ->
            val raw = async { h.repo.chooseBySelectorWithDetails("old", Options(), ContentSettings(), pageContext = page) }
            entered.await(); h.repo.invalidateChooseInstance(); h.sessions.initialize(); release.complete(Unit)
            assertNull(raw.await()); assertEquals("server", h.store.uid)
        }
    }

    @Test fun replacementInstanceClearsPendingButSentResponseKeepsServerIdentity() = runTest {
        Harness(this) { 200 to response }.use { h ->
            val pending = async { h.fetch("old") }
            runCurrent(); advanceTimeBy(5); h.repo.invalidateChooseInstance(); h.sessions.initialize()
            assertNull(pending.await()); advanceTimeBy(10); runCurrent(); assertTrue(h.bodies.isEmpty())
        }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Harness(this) { entered.complete(Unit); release.await(); 200 to response }.use { h ->
            val inflight = async { h.fetch("old") }
            entered.await(); h.repo.invalidateChooseInstance(); h.sessions.initialize(); release.complete(Unit)
            assertNull(inflight.await()); assertEquals("server", h.store.uid)
        }
    }

    @Test fun latestCompatibleGenerationOwnsEveryWave() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.sessions.resetUser()
            val old = h.sessions.snapshot()
            h.sessions.resetUser()
            val current = h.sessions.snapshot()
            val a = async { h.repo.chooseBySelector("same", Options(), ContentSettings(), old, page) }
            val b = async { h.repo.chooseBySelector("same", Options(), ContentSettings(skusOnly = true), current, page) }
            a.await(); b.await()
            assertEquals(2, h.bodies.size)
            assertEquals("session", h.bodies[1].getJSONObject("user").optString("ses"))
            assertEquals("server", h.store.uid)
        }
    }

    @Test fun capturedColdSnapshotAndPremixedContextUseOneLeasePerPost() = runTest {
        Harness(this) { 200 to response }.use { h ->
            val a = async { h.fetch("a", context = page.copy(attributes = mapOf("sdk_version" to "override"))) }
            val b = async { h.fetch("b") }
            assertNotNull(a.await()); assertNotNull(b.await())
            assertEquals(1, h.bodies.size)
            assertTrue(h.bodies.single().getJSONObject("user").isNull("uid"))
            assertEquals("fixture", h.bodies.single().getJSONObject("ctx").getJSONObject("attributes").getString("sdk_version"))
            assertEquals("server", h.store.uid)
        }
    }

    @Test fun noShowDetailsAndGroupRemainSeparateFromOrdinary() = runTest {
        val raw = response.dropLast(1) + ",\"opaque\":{\"keep\":true}}"
        Harness(this) { 200 to raw }.use { h ->
            h.warm()
            val ordinary = async { h.fetch("a") }
            val details = async { h.repo.chooseBySelectorWithDetails("b", Options(), ContentSettings(), pageContext = page) }
            val noShow = async { h.repo.chooseByCampaignIdWithDetails("c", Options(), ContentSettings(), pageContext = page) }
            val group = async { h.repo.chooseByGroup("d", Options(), ContentSettings(), pageContext = page) }
            assertNotNull(ordinary.await()); assertNotNull(group.await())
            assertEquals(mapOf("keep" to true), details.await()!!.json["opaque"])
            assertEquals(mapOf("keep" to true), noShow.await()!!.json["opaque"])
            assertEquals(4, h.bodies.size)
        }
    }

    @Test fun noShowRawFailureDoesNotFailConcurrentOrdinaryFetch() = runTest {
        Harness(this) { body ->
            val raw = body.getJSONArray("data").getJSONObject(0).has("campaignId")
            (if (raw) 500 else 200) to response
        }.use { h ->
            h.warm()
            val raw = async { h.repo.chooseByCampaignIdWithDetails("no-show", Options(), ContentSettings(), pageContext = page) }
            val ordinary = async { h.fetch("ordinary") }
            assertNull(raw.await()); assertNotNull(ordinary.await()); assertEquals(2, h.bodies.size)
        }
    }

    @Test fun noShowRawCancellationDoesNotCancelConcurrentOrdinaryFetch() = runTest {
        val entered = CompletableDeferred<Unit>()
        Harness(this) { body ->
            if (body.getJSONArray("data").getJSONObject(0).has("campaignId")) { entered.complete(Unit); awaitCancellation() }
            200 to response
        }.use { h ->
            h.warm()
            val raw = async { h.repo.chooseByCampaignIdWithDetails("no-show", Options(), ContentSettings(), pageContext = page) }
            val ordinary = async { h.fetch("ordinary") }
            entered.await(); raw.cancelAndJoin()
            assertNotNull(ordinary.await()); assertEquals(2, h.bodies.size)
        }
    }

    @Test fun resetWithConcurrentNoShowRawAndOrdinaryFetchCannotAdoptEitherOldResult() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Harness(this) { body ->
            if (body.getJSONArray("data").getJSONObject(0).has("campaignId")) { entered.complete(Unit); release.await() }
            200 to response
        }.use { h ->
            h.warm()
            val raw = async { h.repo.chooseByCampaignIdWithDetails("no-show", Options(), ContentSettings(), pageContext = page) }
            entered.await()
            val ordinary = async { h.fetch("ordinary") }
            runCurrent(); advanceTimeBy(5); h.sessions.resetUser(); release.complete(Unit)
            assertNull(raw.await()); assertNotNull(ordinary.await())
            assertEquals(2, h.bodies.size); assertNull(h.store.uid)
        }
    }

    @Test fun customUserAttributesAreFrozenBeforeScheduling() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            val attributes = mutableMapOf("a" to "original")
            val identity = h.sessions.snapshot().copy(customUser = User(custom = "custom", ses = "s", attributes = attributes))
            val request = async { h.repo.chooseBySelector("a", Options(), ContentSettings(), identity, page) }
            runCurrent(); advanceTimeBy(5); attributes["a"] = "changed"
            assertNotNull(request.await())
            assertEquals("original", h.bodies.single().getJSONObject("user").getJSONObject("attributes").getString("a"))
        }
    }

    @Test fun explicitCustomSnapshotCannotAdoptEvenWhenJsonEqualsSessionUser() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            val session = h.sessions.snapshot()
            val custom = session.copy(customUser = session.knownUser)
            assertNotNull(h.repo.chooseBySelector("a", Options(), ContentSettings(), custom, page))
            assertEquals("warm", h.store.uid)
            assertEquals("warm-session", h.sessions.cachedUser().ses)
        }
    }

    @Test fun customAndSessionProvenanceNeverMergeOrAdoptCustomResponse() = runTest {
        Harness(this) { 200 to response }.use { h ->
            h.warm()
            val session = h.sessions.snapshot()
            val custom = session.copy(customUser = session.knownUser)
            val a = async { h.repo.chooseBySelector("a", Options(), ContentSettings(), session, page) }
            val b = async { h.repo.chooseBySelector("a", Options(), ContentSettings(), custom, page) }
            a.await(); b.await()
            assertEquals(2, h.bodies.size)
        }
        Harness(this) { 200 to response }.use { h ->
            h.warm(); h.sessions.setUser("custom", "s")
            h.fetch("a")
            assertEquals("warm", h.store.uid)
        }
    }
}
