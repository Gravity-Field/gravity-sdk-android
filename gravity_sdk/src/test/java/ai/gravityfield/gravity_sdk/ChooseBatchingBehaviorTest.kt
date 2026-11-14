package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.CustomEvent
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Batched `/choose` together with the 1.4.0 process configuration and offline queue, through the
 * public API against a loopback server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ChooseBatchingBehaviorTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val page = PageContext(ContextType.OTHER, emptyList(), "/batching")
    private val key = "batching-${UUID.randomUUID()}"
    private val section = "batching"
    private val eventStatus = AtomicInteger(200)
    private val chooseBodies = CopyOnWriteArrayList<JSONObject>()
    private val server = HeadlessRecordingServer { path, body ->
        when {
            path.endsWith("/choose") -> { chooseBodies += body; 200 to CONTENT }
            path.endsWith("/event") -> eventStatus.get() to """{"campaigns":[]}"""
            else -> 200 to """{"campaigns":[]}"""
        }
    }

    @Before fun setup() {
        UserIdTestProcess.start()
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialForegroundForTests = true
        server.start()
    }

    @After fun cleanup() = runBlocking {
        if (GravitySDK.isInitialized) {
            GravitySDK.instance.clearQueue()
            GravitySDK.instance.dispose()
        }
        GravitySDK.initialForegroundForTests = null
        UserIdTestProcess.start()
        server.stop()
    }

    @Test fun settingsSetBeforeInitializeReachTheBatchedRequest() = runBlocking {
        GravitySDK.instance.setOptions(Options(isReturnUserInfo = true), ContentSettings(skusOnly = true), "${server.url}/proxy")
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, section, {})

        val results = requestTwoInOneWindow()

        assertTrue(results.all { it != null })
        assertEquals(listOf("/proxy/choose"), server.paths.filter { it.endsWith("/choose") })
        val body = chooseBodies.single()
        assertTrue(body.getJSONObject("options").getBoolean("isReturnUserInfo"))
        val data = body.getJSONArray("data")
        assertEquals(2, data.length())
        repeat(2) { assertTrue(data.getJSONObject(it).getJSONObject("option").getBoolean("skusOnly")) }
    }

    @Test fun proxyChangedDuringTheWindowReceivesTheBatch() = runBlocking {
        val replacement = HeadlessRecordingServer { _, _ -> 200 to CONTENT }
        replacement.start()
        try {
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, section, {})
            coroutineScope {
                val calls = listOf(
                    async(Dispatchers.Unconfined) { GravitySDK.instance.getContentBySelector("a", page) },
                    async(Dispatchers.Unconfined) { GravitySDK.instance.getContentByCampaignId("101", page) },
                )
                GravitySDK.instance.setOptions(null, null, replacement.url)
                withTimeout(5_000) { calls.awaitAll() }
            }
            assertTrue("Nothing reaches the old route", server.paths.none { it.endsWith("/choose") })
            assertEquals(listOf("/choose"), replacement.paths)
        } finally { replacement.stop() }
    }

    @Test fun proxyChangedWhileWaitingForTheSessionReceivesTheRequest() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val first = HeadlessRecordingServer { _, _ ->
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            200 to """{"user":{"uid":"u","ses":"s"},"data":[]}"""
        }
        val replacement = HeadlessRecordingServer { _, _ -> 200 to """{"user":{"uid":"u","ses":"s"},"data":[]}""" }
        first.start(); replacement.start()
        try {
            GravitySDK.instance.setOptions(null, null, first.url)
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, section, {})
            coroutineScope {
                // The cold first request opens the session; the second waits for it before sending.
                val opening = async(Dispatchers.IO) { GravitySDK.instance.getContentBySelectorWithDetails("first", page) }
                withTimeout(5_000) { while (first.paths.isEmpty()) delay(10) }
                val waiting = async(Dispatchers.IO) { GravitySDK.instance.getContentBySelectorWithDetails("second", page) }
                delay(200)
                GravitySDK.instance.setOptions(null, null, replacement.url)
                release.countDown()
                withTimeout(5_000) { opening.await(); waiting.await() }
            }
            assertEquals(listOf("/choose"), first.paths)
            assertEquals(listOf("/choose"), replacement.paths)
            assertEquals("second", JSONObject(replacement.bodies.single()).getJSONArray("data").getJSONObject(0).getString("selector"))
        } finally { release.countDown(); first.stop(); replacement.stop() }
    }

    /** Like Flutter: a request parked behind the cold session goes with the session it opens. */
    @Test fun requestThatWentStaleWhileParkedGoesWithTheCurrentSession() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val opened = java.util.concurrent.atomic.AtomicBoolean(false)
        val users = CopyOnWriteArrayList<JSONObject>()
        val sessions = HeadlessRecordingServer { _, body ->
            users += body.optJSONObject("user") ?: JSONObject()
            if (opened.compareAndSet(false, true)) release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            200 to """{"user":{"uid":"u","ses":"s"},"data":[]}"""
        }
        sessions.start()
        try {
            GravitySDK.instance.setOptions(null, null, sessions.url)
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, section, {})
            coroutineScope {
                val opening = async(Dispatchers.IO) { GravitySDK.instance.getContentBySelectorWithDetails("first", page) }
                withTimeout(5_000) { while (sessions.paths.isEmpty()) delay(10) }
                val parked = listOf(
                    async(Dispatchers.IO) { GravitySDK.instance.getContentBySelector("a", page) },
                    async(Dispatchers.IO) { GravitySDK.instance.getContentBySelectorWithDetails("b", page) },
                )
                delay(200)
                GravitySDK.instance.setUser("custom", "custom-session")
                release.countDown()
                withTimeout(5_000) { opening.await(); parked.awaitAll() }
            }
            assertEquals("The opening request and the two parked ones", 3, users.size)
            users.drop(1).forEach { user ->
                assertEquals("A parked request goes with the opened session, not as a new anonymous user: $user", "s", user.optString("ses"))
            }
        } finally { release.countDown(); sessions.stop() }
    }

    @Test fun successfulBatchedChooseWakesTheOfflineQueue() = runBlocking {
        GravitySDK.instance.setOptions(null, null, server.url)
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, section, {})
        // 499 counts as a network failure: the event stays queued behind a network pause.
        eventStatus.set(499)
        GravitySDK.instance.triggerEventNoShow(listOf(CustomEvent("outage", "Outage")), page)
        assertEquals(1, GravitySDK.instance.getPendingDeliveries())
        eventStatus.set(200)
        val eventsBefore = server.paths.count { it.endsWith("/event") }

        requestTwoInOneWindow()

        withTimeout(3_000) { while (GravitySDK.instance.getPendingDeliveries() != 0) delay(20) }
        assertEquals(1, chooseBodies.size)
        assertEquals(eventsBefore + 1, server.paths.count { it.endsWith("/event") })
    }

    @Test fun repeatedInitializeDuringTheWindowDropsPendingCallsOfTheOldInstance() = runBlocking {
        ChooseSdkHarness().use { h ->
            val selector = async(Dispatchers.Unconfined) { h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE) }
            val campaign = async(Dispatchers.Unconfined) { h.sdk.getContentByCampaignId("101", ChooseSdkHarness.PAGE) }
            assertEquals(2, h.batcher.pendingCount)

            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "replacement-key", "replacement", {})
            h.advance(10); h.until { selector.isCompleted && campaign.isCompleted }

            assertNull(selector.await()); assertNull(campaign.await())
            assertEquals(0, h.chooseCount)
        }
    }

    @Test fun disposeDuringTheWindowDropsPendingCalls() = runBlocking {
        ChooseSdkHarness().use { h ->
            val selector = async(Dispatchers.Unconfined) { h.sdk.getContentBySelector("a", ChooseSdkHarness.PAGE) }
            val campaign = async(Dispatchers.Unconfined) { h.sdk.getContentByCampaignId("101", ChooseSdkHarness.PAGE) }
            assertEquals(2, h.batcher.pendingCount)

            h.sdk.dispose()
            h.advance(10); h.until { selector.isCompleted && campaign.isCompleted }

            assertNull(selector.await()); assertNull(campaign.await())
            assertEquals(0, h.chooseCount)
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "after-dispose", "after-dispose", {})
        }
    }

    private suspend fun requestTwoInOneWindow() = withTimeout(5_000) {
        coroutineScope {
            listOf(
                async(Dispatchers.Unconfined) { GravitySDK.instance.getContentBySelector("a", page) },
                async(Dispatchers.Unconfined) { GravitySDK.instance.getContentByCampaignId("101", page) },
            ).awaitAll()
        }
    }

    private companion object {
        const val CONTENT = """{"user":{"uid":"u","ses":"s"},"data":[
            {"selector":"a","payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c-a","deliveryMethod":"inline","contentType":"native","variables":{"elements":[]}}]}]},
            {"campaignId":"101","payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"c-b","deliveryMethod":"inline","contentType":"native","variables":{"elements":[]}}]}]}]}"""
    }
}
