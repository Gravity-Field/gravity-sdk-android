package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.Activity
import android.app.Application
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueForegroundTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun navigationKeepsThePauseAndBackgroundReturnEndsOnlyANetworkPause() = runBlocking<Unit> {
        val fixture = Fixture()
        try {
            var current = fixture.activity()
            fixture.queue.flush(force = false)
            fixture.raise()
            repeat(5) {
                val next = fixture.activity()
                current.pause().stop()
                current = next
                fixture.queue.flush(force = false)
            }
            assertEquals("Navigation must not pierce the network pause", 1, fixture.hits.get())
            assertEquals(1, fixture.sdk.getPendingDeliveries())

            current.pause().stop()
            current = fixture.activity()
            fixture.queue.flush(force = false)
            assertEquals("A return from the background (no Activity started) ends a network pause", 2, fixture.hits.get())
            assertEquals(1, fixture.sdk.getPendingDeliveries())
            repeat(5) { current.pause().resume(); fixture.queue.flush(force = false) }
            assertEquals("Resuming the same started Activity does not signal foreground", 2, fixture.hits.get())

            // The server answers now: its pause outlasts a return from the background (row 3).
            fixture.status.set(503)
            current.pause().stop()
            current = fixture.activity()
            fixture.queue.flush(force = false)
            assertEquals(3, fixture.hits.get())
            current.pause().stop()
            current = fixture.activity()
            fixture.queue.flush(force = false)
            assertEquals("A background return does not end a server pause", 3, fixture.hits.get())
            assertEquals(1, fixture.sdk.getPendingDeliveries())
            current.pause().stop()
        } finally { fixture.close() }
    }

    @Test fun firstActivityStartDoesNotRepeatTheStartupQueueWake() = runBlocking<Unit> {
        // The app was visible at initialize: its first Activity start is no return from the background.
        val fixture = Fixture()
        try {
            fixture.raise()
            val first = fixture.activity()
            fixture.queue.flush(force = false)
            assertEquals("The initial Activity is already covered by worker startup", 1, fixture.hits.get())
            assertEquals(1, fixture.sdk.getPendingDeliveries())
            first.pause().stop()
        } finally { fixture.close() }
    }

    private class Fixture {
        private val previousReporting = GravitySDK.instance.errorReportingEnabled
        private val application = RuntimeEnvironment.getApplication() as Application
        private val key = "foreground-${UUID.randomUUID()}"
        private val section = "foreground"
        private val controllers = mutableListOf<ActivityController<Activity>>()
        val hits = AtomicInteger()
        // HTTP 499: a network failure, which the foreground ends; 503 gives a server pause.
        val status = AtomicInteger(499)
        private val server = HeadlessRecordingServer { path, _ ->
            if (path == "/event") hits.incrementAndGet()
            status.get() to "{}"
        }
        private val repo = GravityRepository.instance
        private val sessions = GravityRepository.sessionManager
        private val hash = MessageDigest.getInstance("SHA-256")
            .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
        // Reuse the SDK's actual shared outbox registry and transport, injecting only
        // monotonic time so lifecycle assertions cannot race a real retry deadline.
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
            GravitySDK.initialForegroundForTests = true
            server.start()
            GravitySDK.initialize(application, key, section, {})
            sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
        }
        fun activity(): ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java)
            .also { controllers += it }.create().start().resume()

        suspend fun raise() {
            assertNull(sdk.triggerEventNoShow(listOf(CustomEvent("outage", "Outage")),
                PageContext(ContextType.OTHER, emptyList(), "foreground")))
            queue.flush(force = false)
            assertEquals(1, hits.get())
        }

        suspend fun close() {
            try {
                for (controller in controllers) controller.destroy()
                sdk.clearQueue()
                sdk.dispose()
            } finally {
                server.stop()
                GravitySDK.instance.errorReportingEnabled = previousReporting
                GravitySDK.initialForegroundForTests = null
            }
        }
    }
}
