package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.EngagementHttpException
import ai.gravityfield.gravity_sdk.network.EngagementTransport
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.QueuedVisibleImpression
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionDelivery
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionStore
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

/** clearQueue drops every namespace's events and never WRIMP (row 13, decisions 9 and 10, N3, N6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ClearQueueWrimpTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val application = RuntimeEnvironment.getApplication() as Application
    private val json = Json { encodeDefaults = true }
    private var previousReporting = false
    private val keyA = "clear-a-${UUID.randomUUID()}"
    private val keyB = "clear-b-${UUID.randomUUID()}"
    private val section = "clear"
    private val eventStatus = java.util.concurrent.atomic.AtomicInteger(401)
    private val wrimpStatus = java.util.concurrent.atomic.AtomicInteger(503)
    private val server = HeadlessRecordingServer { path, _ ->
        when {
            // No body with a 401: the JVM's HttpURLConnection drops it (see OfflineQueueConfigurationPauseTest).
            path.endsWith("/event") -> eventStatus.get().let { it to if (it == 401) "" else "{}" }
            path.startsWith("/wrimp") -> wrimpStatus.get() to ""
            else -> 200 to "{}"
        }
    }

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
    }

    @After fun cleanup() = runBlocking {
        try {
            GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings()
            if (GravitySDK.isInitialized) {
                GravitySDK.instance.clearQueue()
                GravitySDK.instance.dispose()
            }
        } finally {
            server.stop()
            GravitySDK.instance.errorReportingEnabled = previousReporting
        }
    }

    private fun hash(key: String) = MessageDigest.getInstance("SHA-256")
        .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }

    private fun events() = File(application.noBackupFilesDir, "gravity-events")
    private fun wrimpFile(key: String) = File(application.noBackupFilesDir, "gravity-wrimp/${hash(key)}.json")

    private fun event(body: String) = QueuedEvent(body = body, createdAtMillis = System.currentTimeMillis())
    private fun impression(url: String) = QueuedVisibleImpression(campaignId = "campaign", contentId = "content",
        identity = VisibleImpressionStore.ANONYMOUS_IDENTITY, urls = listOf(url))

    private fun wrimpEntries(key: String) = json.parseToJsonElement(wrimpFile(key).readText()).jsonArray.size

    @Test fun clearQueueRemovesAllNamespacesButNotWrimp() = runBlocking {
        events().mkdirs()
        val own = File(events(), "${hash(keyA)}.json")
        val other = File(events(), "${hash(keyB)}.json")
        own.writeText(json.encodeToString(listOf(event("""{"own":1}"""))))
        other.writeText(json.encodeToString(listOf(event("""{"other":1}"""), event("""{"other":2}"""))))
        File(events(), "${hash(keyB)}.json.tmp").writeText("[]")
        File(events(), "unrelated.json").writeText("[]")
        wrimpFile(keyA).parentFile!!.mkdirs()
        wrimpFile(keyA).writeText(json.encodeToString(listOf(impression("${server.url}/wrimp"))))

        // Disabled: the queue keeps its entries and sends nothing to the default endpoint.
        GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings(enabled = false)
        GravitySDK.initialize(application, keyA, section, {})
        GravitySDK.instance.setOptions(null, null, server.url)
        assertEquals("Only the current namespace is counted", 1, GravitySDK.instance.getPendingDeliveries())

        GravitySDK.instance.clearQueue()

        val left = events().listFiles()!!.filter { it.name.matches(Regex("[a-f0-9]{64}\\.json(\\.tmp)?")) }
        assertEquals(listOf(own.name), left.map { it.name })
        assertEquals("[]", own.readText())
        assertTrue("Files that are not a namespace stay", File(events(), "unrelated.json").exists())
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())
        assertEquals("WRIMP keeps its entry and its 24-hour protection", 1, wrimpEntries(keyA))
        // The SDK's own store (one per namespace in the process) still blocks the campaign.
        val store = VisibleImpressionStore.open(application.packageName + ":" + hash(keyA), { wrimpFile(keyA) })
        assertTrue(store.blocks("campaign", null))
    }

    /** The SDK's own registry entry for [key] on its real file, as initialize would open it. */
    private fun register(key: String, store: ai.gravityfield.gravity_sdk.outbox.EventQueueStore =
        FileEventQueueStore(File(events(), "${hash(key)}.json"))): EventOutbox =
        EventOutbox.open(application.applicationInfo.dataDir + ":" + hash(key)) {
            EventOutbox(store, { GravitySDK.instance.offlineQueueSettings }, { error("not sent") })
        }

    /** A queue open in this process was cleared by its outbox; its file is not deleted under it. */
    @Test fun clearQueueKeepsFilesOfOpenQueues() = runBlocking {
        events().mkdirs()
        val otherFile = File(events(), "${hash(keyB)}.json")
        otherFile.writeText(json.encodeToString(listOf(event("""{"other":1}"""))))
        GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings(enabled = false)
        val other = register(keyB)
        assertEquals(1, other.pendingCount())
        GravitySDK.initialize(application, keyA, section, {})

        GravitySDK.instance.clearQueue()

        assertTrue(otherFile.exists())
        assertEquals("[]", otherFile.readText())
        assertEquals(0, other.pendingCount())
    }

    /** A queue whose storage fails does not stop the other namespaces' files from going. */
    @Test fun clearQueueDeletesOtherNamespacesWhenAQueueFails() = runBlocking {
        events().mkdirs()
        val foreign = File(events(), "${hash("clear-c-${UUID.randomUUID()}")}.json")
        foreign.writeText("[]")
        val failing = ai.gravityfield.gravity_sdk.outbox.MemoryEventQueueStore().apply { failWrite = true }
        register(keyB, failing)
        GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings(enabled = false)
        GravitySDK.initialize(application, keyA, section, {})
        try {
            assertThrows(java.io.IOException::class.java) { runBlocking { GravitySDK.instance.clearQueue() } }
            assertFalse(foreign.exists())
        } finally { failing.failWrite = false }
    }

    /** Decision 10: a queue pause holds back /event only; a WRIMP goes out meanwhile. */
    @Test fun queuePauseDoesNotHoldBackWrimp() = runBlocking {
        wrimpStatus.set(200)
        GravitySDK.initialize(application, keyA, section, {})
        GravitySDK.instance.setOptions(null, null, server.url)
        assertNull(GravitySDK.instance.triggerEventNoShow(listOf(CustomEvent("outage", "Outage")),
            PageContext(ContextType.OTHER, emptyList(), "clear")))
        assertEquals(1, server.paths.count { it.endsWith("/event") })
        assertEquals(1, GravitySDK.instance.getPendingDeliveries())

        GravitySDK.instance.visibleImpressionDelivery.enqueue(impression("${server.url}/wrimp?id=1"))
        // The SDK's own wake: a network callback, which also wakes the paused /event queue.
        val connectivity = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        Shadows.shadowOf(connectivity).networkCallbacks.forEach { it.onAvailable(ShadowNetwork.newInstance(1)) }

        val deadline = System.currentTimeMillis() + 5_000
        while (server.paths.none { it.startsWith("/wrimp") } && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(listOf("/wrimp?id=1"), server.paths.filter { it.startsWith("/wrimp") })
        Thread.sleep(200)
        assertEquals("The configuration pause still holds /event", 1, server.paths.count { it.endsWith("/event") })
        assertEquals(1, GravitySDK.instance.getPendingDeliveries())
    }

    /** N6: a delivered URL of a WRIMP is not sent again after a restart, only the one that failed. */
    @Test fun wrimpProgressPerUrlSurvivesRestart() = runBlocking {
        val file = File(application.noBackupFilesDir, "wrimp-progress-${UUID.randomUUID()}/queue.json")
        val first = CopyOnWriteArrayList<String>()
        VisibleImpressionDelivery(send = { url -> first += url; if (url == "https://example.com/u2") throw EngagementHttpException(503) },
            retryable = EngagementTransport::isRetryable, pause = {}, store = VisibleImpressionStore(file))
            .apply {
                enqueue(QueuedVisibleImpression(campaignId = "c", contentId = "content", identity = "uid:",
                    urls = listOf("https://example.com/u1", "https://example.com/u2")))
                resume()
            }
        assertEquals(listOf("https://example.com/u1") + List(3) { "https://example.com/u2" }, first)

        // Restart: a new store and delivery read the file.
        val restarted = VisibleImpressionStore(file)
        assertEquals(listOf("https://example.com/u2"), restarted.all().single().urls)
        val second = CopyOnWriteArrayList<String>()
        VisibleImpressionDelivery(send = { second += it }, retryable = EngagementTransport::isRetryable, pause = {},
            store = restarted).resume()
        assertEquals(listOf("https://example.com/u2"), second)
        assertTrue(restarted.all().isEmpty())
    }
}
