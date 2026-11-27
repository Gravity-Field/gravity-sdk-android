package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.PauseKind
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * What wakes the queue: a successful online request does; the queue's own deliveries and WRIMP or
 * engagement requests do not, so a background flush stays one send and pacing holds. A repeated
 * initialize with the same key keeps the shared queue loop and its send on the wire.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueWakeTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun backgroundFlushSendsOneEventAndItsDeliveryWakesNothing() = runBlocking<Unit> {
        val fixture = Fixture(foreground = false)
        try {
            fixture.queueThree()
            fixture.status.set(200)
            fixture.sdk.flushQueue()
            Thread.sleep(1_500)
            assertEquals("One send in the background; its 2xx starts no other", 1, fixture.eventTimes.size)
            assertEquals(2, fixture.sdk.getPendingDeliveries())
        } finally { fixture.close() }
    }

    @Test fun foregroundFlushSendsAllPaced() = runBlocking<Unit> {
        val fixture = Fixture(foreground = true)
        try {
            fixture.queueThree()
            fixture.status.set(200)
            fixture.sdk.flushQueue()
            Thread.sleep(500)
            val times = fixture.eventTimes.toList()
            assertEquals(3, times.size)
            times.zipWithNext { a, b ->
                assertTrue("Sends 200 ms apart, got ${(b - a) / 1_000_000} ms", b - a >= 200_000_000L)
            }
            assertEquals(0, fixture.sdk.getPendingDeliveries())
        } finally { fixture.close() }
    }

    @Test fun engagementDeliveryDoesNotWakeTheQueueButAnOnlineEventDoes() = runBlocking<Unit> {
        val fixture = Fixture(foreground = true)
        try {
            fixture.raise()
            assertEquals(PauseKind.NETWORK, fixture.queue.pauseKind())
            fixture.status.set(200)
            GravityRepository.instance.trackEngagementEvent(listOf("${fixture.server.url}/wrimp"), fixture.key)
            Thread.sleep(1_000)
            assertTrue(fixture.server.paths.contains("/wrimp"))
            assertEquals("A WRIMP 2xx ends no network pause", 1, fixture.eventTimes.size)
            assertEquals(PauseKind.NETWORK, fixture.queue.pauseKind())
            assertEquals(1, fixture.sdk.getPendingDeliveries())

            assertNull(fixture.sdk.triggerEventNoShow(listOf(CustomEvent("online", "Online")),
                PageContext(ContextType.OTHER, emptyList(), "wake")))
            fixture.awaitPending(0)
            assertEquals("The online 2xx woke the queue, which sent the waiting event", 3, fixture.eventTimes.size)
        } finally { fixture.close() }
    }

    @Test fun initializeWithTheSameKeyKeepsTheSendOnTheWire() = runBlocking<Unit> {
        val fixture = Fixture(foreground = true)
        try {
            fixture.raise()
            val onWire = CountDownLatch(1)
            val answer = CountDownLatch(1)
            fixture.hold.set { onWire.countDown(); answer.await(4, TimeUnit.SECONDS) }
            fixture.status.set(200)
            fixture.queue.onRequestSucceeded() // the queue loop sends the entry
            assertTrue(onWire.await(4, TimeUnit.SECONDS))
            GravitySDK.initialize(fixture.application, fixture.key, fixture.section, {})
            answer.countDown()
            fixture.awaitPending(0)
            assertNull("The send was not cancelled into a network pause", fixture.queue.pauseKind())
            assertEquals(2, fixture.eventTimes.size)
            assertEquals("One Application callback", 1, fixture.foregroundCallbacks())
            val connectivity = fixture.application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            assertEquals("One network callback", 1, Shadows.shadowOf(connectivity).networkCallbacks.size)
        } finally { fixture.close() }
    }

    private class Fixture(foreground: Boolean) {
        private val previousReporting = GravitySDK.instance.errorReportingEnabled
        val application = RuntimeEnvironment.getApplication() as Application
        val key = "wake-${UUID.randomUUID()}"
        val section = "wake"
        // 499 is a network failure: the entry stays queued behind a network pause.
        val status = AtomicInteger(499)
        val hold = AtomicReference<(() -> Unit)?>(null)
        val eventTimes = CopyOnWriteArrayList<Long>()
        val server = HeadlessRecordingServer { path, _ ->
            if (path == "/event") {
                eventTimes += System.nanoTime()
                hold.getAndSet(null)?.invoke()
                status.get() to "{}"
            } else 200 to "{}"
        }
        private val repo = GravityRepository.instance
        private val sessions = GravityRepository.sessionManager
        private val hash = MessageDigest.getInstance("SHA-256")
            .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
        // The SDK's own registry entry and transport, with a clock that stands still: no pause
        // ends by itself, so only a wake-up or a flush can send.
        val queue = EventOutbox.open(application.applicationInfo.dataDir + ":" + hash) {
            EventOutbox(
                FileEventQueueStore(File(application.noBackupFilesDir, "gravity-events/$hash.json")),
                { OfflineQueueSettings() }, { repo.sendQueuedEvent(it, key) },
                onReport = { repo.reportEventQueue(it) },
                withIdentity = { entry, action ->
                    sessions.withEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion, action)
                },
                replay = { entry, resolve -> repo.sendDeferredEvent(entry, key, resolve) },
                retryClock = { 0L }, jitter = { 0.5 },
            )
        }
        val sdk: GravitySDK
        init {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialForegroundForTests = foreground
            server.start()
            GravitySDK.initialize(application, key, section, {})
            sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
        }

        suspend fun raise() {
            val before = eventTimes.size
            assertNull(sdk.triggerEventNoShow(listOf(CustomEvent("outage", "Outage")),
                PageContext(ContextType.OTHER, emptyList(), "wake")))
            assertEquals(before + 1, eventTimes.size)
        }

        suspend fun queueThree() {
            repeat(3) { raise() }
            assertEquals(3, sdk.getPendingDeliveries())
            assertEquals(PauseKind.NETWORK, queue.pauseKind())
            eventTimes.clear()
        }

        suspend fun awaitPending(count: Int) {
            val deadline = System.currentTimeMillis() + 4_000
            while (sdk.getPendingDeliveries() != count && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(count, sdk.getPendingDeliveries())
        }

        fun foregroundCallbacks(): Int {
            val field = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks").apply { isAccessible = true }
            val callbacks = synchronized(field.get(application)!!) { (field.get(application) as ArrayList<*>).toList() }
            return callbacks.count { it!!.javaClass.name.startsWith(GravitySDK::class.java.name) }
        }

        suspend fun close() {
            try {
                status.set(200)
                GravitySDK.instance.clearQueue()
                GravitySDK.instance.dispose()
            } finally {
                server.stop()
                GravitySDK.instance.errorReportingEnabled = previousReporting
                GravitySDK.initialForegroundForTests = null
            }
        }
    }
}
