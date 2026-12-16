package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class AutomaticDelayDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val page = PageContext(ContextType.OTHER, emptyList(), "/delay")
    @Test fun lockReleasesDelayedReservationAndUnlockCanShowTheSameCampaign() = exercise(true)
    @Test fun identityChangeAbortsTheDelayedCampaign() = exercise(false)
    private fun exercise(lock: Boolean) {
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        val server = RecordingServer().also { it.start() }
        val events = CopyOnWriteArrayList<TrackingEvent>()
        server.campaigns = JSONArray("""[{"campaignId":"101","delayTime":10000}]""")
        server.chooseData = JSONArray("""[{"payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"delayed","contentType":"native","deliveryMethod":"modal","variables":{"onVisibleImpression":{"action":"unknown"},"elements":[{"type":"text","text":"Delayed campaign"}]}}]}]}]""")
        GravitySDK.initialize(rule.activity, "local-delay", "local-delay", { events.add(it) })
        val sdk = GravitySDK.instance
        sdk.setOptions(null, null, server.url); sdk.setUser("delay-owner", "delay-session")
        try {
            rule.setContent { Text("Host screen") }
            rule.runOnIdle { sdk.trackView(page, rule.activity) }
            rule.waitUntil(5_000) { events.any { it is ContentLoadEvent } }
            val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
            val job = requireNotNull(scope.coroutineContext[Job]).children.single()
            val done = CountDownLatch(1); val finishedAt = AtomicLong()
            job.invokeOnCompletion { finishedAt.set(System.nanoTime()); done.countDown() }
            val start = AtomicLong()
            rule.runOnIdle {
                start.set(System.nanoTime())
                if (lock) sdk.lockPresentation() else sdk.setUser("next-owner", "next-session")
            }
            assertTrue("Invalidation must not wait for the 10-second campaign delay", done.await(500, TimeUnit.MILLISECONDS))
            val elapsed = (finishedAt.get() - start.get()) / 1_000_000
            assertTrue("50ms polling within the 100ms release deadline: ${elapsed}ms", elapsed <= 100)
            println("automatic delay invalidation lock=$lock: ${elapsed}ms")
            rule.runOnIdle {
                assertTrue(events.none { it is ContentImpressionEvent || it is ContentCloseEvent })
                val probe = sdk.presentationGate.beginRequest(page.location, false)
                val reservation = sdk.presentationGate.reserve("101", probe)
                assertNotNull("Invalidation must release the old reservation", reservation)
                sdk.presentationGate.cancel(reservation!!)
            }
            rule.onNodeWithText("Delayed campaign").assertDoesNotExist()
            if (lock) {
                server.campaigns = JSONArray("""[{"campaignId":"101","delayTime":0}]""")
                rule.runOnIdle { sdk.unlockPresentation(); sdk.trackView(page, rule.activity) }
                rule.waitUntil(5_000) { rule.onAllNodesWithText("Delayed campaign").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                rule.onNodeWithText("Delayed campaign").assertIsDisplayed()
                rule.waitUntil(5_000) { events.filterIsInstance<ContentImpressionEvent>().size == 1 }
                assertEquals(2, server.recorded.count { it.path.endsWith("/choose") })
            }
        } finally {
            rule.runOnIdle { sdk.dispose() }
            server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
