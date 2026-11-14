package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ChooseBatchingWireTest {
    private lateinit var server: RecordingServer
    private val page = PageContext(ContextType.OTHER, emptyList(), "/choose-batching")
    private val reporting = GravitySDK.instance.errorReportingEnabled

    @Before fun setup() {
        GravitySDK.instance.errorReportingEnabled = false
        server = RecordingServer().also { it.start() }
        GravitySDK.initialize(InstrumentationRegistry.getInstrumentation().targetContext, "key", "section", {})
        GravitySDK.instance.setUser("batch-user", "session")
        GravitySDK.instance.setOptions(null, null, server.url)
    }
    @After fun cleanup() {
        GravitySDK.instance.dispose()
        server.stop()
        GravitySDK.instance.errorReportingEnabled = reporting
    }

    @Test fun perCallRulesReachCombinedBodyAndEqualRulesDeduplicate() = runTest {
        val clock = ChooseDeviceClock(backgroundScope)
        try {
            val sdk = GravitySDK.instance
            val firstRules = listOf(RtRule("filter", emptyList(), id = 7))
            val a = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("a", page, firstRules) }
            val duplicate = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("a", page, firstRules) }
            val b = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("b", page, listOf(RtRule("filter", emptyList(), id = 9))) }
            runCurrent(); advanceTimeBy(10); runCurrent()
            assertNotNull(a.await()); assertNotNull(duplicate.await()); assertNotNull(b.await())
            val post = server.recorded.single { it.path.endsWith("/choose") }
            val data = post.body.getJSONArray("data")
            assertEquals(2, data.length())
            assertEquals(listOf(7, 9), (0 until data.length()).map { data.getJSONObject(it).getJSONArray("rules").getJSONObject(0).getInt("id") }.sorted())
        } finally { clock.close() }
    }

    @Test fun selectorCampaignAndDuplicateShareOnePost() = runTest {
        val clock = ChooseDeviceClock(backgroundScope)
        try {
            val sdk = GravitySDK.instance
            val a = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("101", page) }
            val b = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentByCampaignId("101", page) }
            val duplicate = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("101", page) }
            runCurrent(); advanceTimeBy(9); runCurrent()
            assertTrue(server.recorded.isEmpty())
            advanceTimeBy(1); runCurrent()
            assertNotNull(a.await()); assertNotNull(b.await()); assertNotNull(duplicate.await())
            val posts = server.recorded.filter { it.path.endsWith("/choose") }
            assertEquals(1, posts.size)
            val items = posts.single().body.getJSONArray("data")
            assertEquals(2, items.length())
            assertEquals("101", items.getJSONObject(0).getString("selector"))
            assertEquals("101", items.getJSONObject(1).getString("campaignId"))
        } finally { clock.close() }
    }

    @Test fun detailsAndNoShowRemainIndependentOfOrdinaryContent() = runBlocking {
        server.campaigns = JSONArray("""[{"campaignId":"101","priority":1}]""")
        server.chooseData = JSONArray("""[{"payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c","contentType":"native","deliveryMethod":"modal"}]}]}]""")
        val sdk = GravitySDK.instance
        val ordinary = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("ordinary", page) }
        val raw = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelectorWithDetails("raw", page) }
        val noShow = async(start = CoroutineStart.UNDISPATCHED) { sdk.trackViewNoShow(page) }
        assertNotNull(ordinary.await()); assertNotNull(raw.await()); assertNotNull(noShow.await())
        val posts = server.recorded.filter { it.path.endsWith("/choose") }
        assertEquals(3, posts.size)
        assertTrue(posts.all { it.body.getJSONArray("data").length() == 1 })
    }

    @Test fun cancelledDuplicateDoesNotCancelSurvivingCaller() = runTest {
        val clock = ChooseDeviceClock(backgroundScope)
        try {
            val sdk = GravitySDK.instance
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("same", page) }
            val survivor = async(start = CoroutineStart.UNDISPATCHED) { sdk.getContentBySelector("same", page) }
            cancelled.cancelAndJoin()
            runCurrent(); advanceTimeBy(10); runCurrent()
            assertNotNull(survivor.await())
            assertEquals(1, server.recorded.count { it.path.endsWith("/choose") })
        } finally { clock.close() }
    }
}
