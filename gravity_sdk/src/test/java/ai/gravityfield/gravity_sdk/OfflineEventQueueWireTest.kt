package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.os.Looper
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineEventQueueWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun unchangedAnonymousQueueEstablishesSessionForLaterVisit() = runBlocking<Unit> {
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val bodies = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        val server = HeadlessRecordingServer { path, body ->
            bodies += path to body
            if (!online.get()) 503 to "{}"
            else 200 to """{"user":{"uid":"assigned","ses":"shared-session"},"campaigns":[]}"""
        }.also { it.start() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "same-owner-${UUID.randomUUID()}", "queue", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.resetUser()
            val page = PageContext(ContextType.OTHER, emptyList(), "same-owner")
            sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline")), page)
            assertEquals(1, sdk.getPendingDeliveries())
            online.set(true)
            sdk.flushQueue()
            assertEquals("assigned", sdk.getUserId())
            sdk.trackViewNoShow(page)
            val visit = bodies.last { it.first == "/visit" }.second.getJSONObject("user")
            assertEquals("assigned", visit.getString("uid"))
            assertEquals("shared-session", visit.getString("ses"))
        } finally {
            GravitySDK.instance.dispose(); server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }

    @Test fun resetAndRestartKeepCustomIdentityWithoutRetrospectiveCampaigns() = exercise(true)
    @Test fun anonymous503ResetRestoreAndRestartRetainsOriginalUser() = exercise(false)

    private fun exercise(custom: Boolean) = runBlocking<Unit> {
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val paths = CopyOnWriteArrayList<String>()
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val server = HeadlessRecordingServer { path, body ->
            paths += path
            bodies += body
            if (online.get()) 200 to """{"user":{"uid":"${if (custom) "obsolete" else "assigned"}","ses":"replayed-session"},"campaigns":[{"campaignId":"101","priority":1}]}"""
            else 503 to "{}"
        }
        val key = "offline-${UUID.randomUUID()}"
        fun initialize() {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, "offline", { callbacks += it })
            GravitySDK.instance.setOptions(null, null, server.url)
            GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings()
        }
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            initialize()
            var sdk = GravitySDK.instance
            sdk.resetUser()
            if (custom) sdk.setUser("original-custom", "original-session")
            val result = sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline", eventTime = Date(1000L))),
                PageContext(ContextType.OTHER, emptyList(), "offline"))
            assertNull(result)
            assertEquals(1, sdk.getPendingDeliveries())
            val original = bodies.first().toString()
            assertEquals("1970-01-01T00:00:01.000Z", bodies.first().getJSONArray("data").getJSONObject(0).getString("eventTime"))
            if (custom) assertEquals("original-custom", bodies.first().getJSONObject("user").getString("custom"))
            else assertTrue(bodies.first().getJSONObject("user").isNull("uid"))
            sdk.resetUser()
            assertEquals(1, sdk.getPendingDeliveries())
            sdk.restoreUserId("current-user")
            sdk.dispose()
            initialize()
            sdk = GravitySDK.instance
            online.set(true)
            sdk.flushQueue()
            assertEquals(0, sdk.getPendingDeliveries())
            assertEquals("current-user", sdk.getUserId())
            assertTrue(bodies.size >= 2)
            assertTrue(bodies.all { it.toString() == original })
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(callbacks.isEmpty())
            assertTrue(paths.all { it == "/event" })
            sdk.clearQueue()
            assertEquals(0, sdk.getPendingDeliveries())
        } finally {
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = true
        }
    }
    @Test fun clearDropsHeadlessEventStillWaitingForSession() = clearWhileSessionPending(true)
    @Test fun clearDropsAutomaticEventStillWaitingForSession() = clearWhileSessionPending(false)

    private fun clearWhileSessionPending(headless: Boolean) = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val paths = CopyOnWriteArrayList<String>()
        val server = HeadlessRecordingServer { path, _ ->
            paths += path
            if (path == "/visit") {
                entered.complete(Unit)
                check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
            }
            200 to """{"user":{"uid":"owner","ses":"session"},"campaigns":[]}"""
        }
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "clear-${UUID.randomUUID()}", "clear", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.resetUser()
            val page = PageContext(ContextType.OTHER, emptyList(), "clear")
            val first = async { sdk.trackViewNoShow(page) }
            withTimeout(15_000) { entered.await() }
            val events = listOf(CustomEvent("clear", "Clear"))
            val pending = if (headless) async(start = CoroutineStart.UNDISPATCHED) { sdk.triggerEventNoShow(events, page) }
                else { sdk.triggerEvent(events, page, RuntimeEnvironment.getApplication()); null }
            sdk.clearQueue()
            release.countDown()
            withTimeout(15_000) {
                first.await()
                pending?.await()
                val scope = GravitySDK::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(sdk) as CoroutineScope
                scope.coroutineContext[Job]!!.children.toList().joinAll()
            }
            assertEquals(listOf("/visit"), paths.toList())
            assertEquals(0, sdk.getPendingDeliveries())
        } finally {
            release.countDown()
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = true
        }
    }

    @Test fun anonymousRestartBindsToDeviceUidOnceAndNeverToLaterRestoredUser() = runBlocking<Unit> {
        val bodies = CopyOnWriteArrayList<JSONObject>()
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val server = HeadlessRecordingServer { path, body ->
            if (path == "/event") {
                bodies += body
                if (online.get()) 200 to """{"user":{"uid":"poison","ses":"obsolete"},"campaigns":[{"campaignId":"101","priority":1}]}"""
                else 503 to "{}"
            } else 200 to """{"user":{"uid":"device","ses":"device-session"},"campaigns":[]}"""
        }
        val key = "lifetime-${UUID.randomUUID()}"
        fun initialize() {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), key, "lifetime", { callbacks += it })
            GravitySDK.instance.setOptions(null, null, server.url)
        }
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        try {
            initialize()
            var sdk = GravitySDK.instance
            sdk.resetUser()
            val page = PageContext(ContextType.OTHER, emptyList(), "lifetime")
            sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline", eventTime = Date(1000L))), page)
            assertTrue(bodies.first().getJSONObject("user").isNull("uid"))
            sdk.offlineQueueSettings = OfflineQueueSettings(enabled = false)
            sdk.trackViewNoShow(page)
            assertEquals("device", sdk.getUserId())
            sdk.dispose()
            initialize()
            sdk = GravitySDK.instance
            sdk.offlineQueueSettings = OfflineQueueSettings()
            sdk.flushQueue()
            assertEquals("device", bodies.last().getJSONObject("user").optString("uid"))
            assertEquals(1, sdk.getPendingDeliveries())
            sdk.restoreUserId("later")
            online.set(true)
            sdk.flushQueue()
            assertEquals("device", bodies.last().getJSONObject("user").getString("uid"))
            assertEquals("later", sdk.getUserId())
            assertEquals("1970-01-01T00:00:01.000Z", bodies.last().getJSONArray("data").getJSONObject(0).getString("eventTime"))
            assertEquals(0, sdk.getPendingDeliveries())
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(callbacks.isEmpty())
        } finally {
            GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings()
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = true
        }
    }

}
