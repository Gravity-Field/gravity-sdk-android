package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.Activity
import android.app.Application
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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

/** Row 18: the queue follows the started Activities into the background and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueBackgroundTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun initializeTakesTheBackgroundAndAnActivityStartBringsTheQueueBack() = runBlocking<Unit> {
        val fixture = Fixture(initialForeground = false)
        try {
            assertFalse("Initialized while not visible: no queue timer", fixture.queue.isForeground)
            assertEquals("In the background the queue loop waits for wake-ups only", NO_TIMER, fixture.lastIdle())
            val first = fixture.activity()
            assertTrue(fixture.queue.isForeground)
            assertNotNull("The return wakes the queue", fixture.nextIdle())
            first.pause().stop()
            assertFalse("The last started Activity stopped", fixture.queue.isForeground)
        } finally { fixture.close() }
    }

    @Test fun activityStartAndStopSwitchTheQueue() = runBlocking<Unit> {
        val fixture = Fixture(initialForeground = true)
        try {
            assertTrue(fixture.queue.isForeground)
            val a = fixture.activity()
            assertTrue(fixture.queue.isForeground)
            a.pause().stop()
            assertFalse(fixture.queue.isForeground)
            assertEquals(NO_TIMER, fixture.lastIdle())
            val b = fixture.activity()
            assertTrue(fixture.queue.isForeground)
            b.pause().stop()
            assertFalse(fixture.queue.isForeground)
        } finally { fixture.close() }
    }

    @Test fun navigationKeepsTheForegroundWithoutAWake() = runBlocking<Unit> {
        val fixture = Fixture(initialForeground = true)
        try {
            var current = fixture.activity()
            fixture.drainIdle()
            repeat(3) {
                val next = fixture.activity()
                current.pause().stop()
                current = next
                assertTrue("A -> B keeps one Activity started", fixture.queue.isForeground)
            }
            assertNull("Navigation neither ends a pause nor wakes the queue", fixture.idle.poll(300, TimeUnit.MILLISECONDS))
            current.pause().stop()
            assertFalse(fixture.queue.isForeground)
        } finally { fixture.close() }
    }

    @Test fun anActivityStartedBeforeInitializeTakesTheQueueToTheBackgroundWhenItStops() = runBlocking<Unit> {
        val early = Robolectric.buildActivity(Activity::class.java).create().start().resume()
        val fixture = Fixture(initialForeground = true)
        try {
            assertTrue(fixture.queue.isForeground)
            early.pause().stop()
            assertFalse("The SDK did not see it start, but its stop leaves nothing started", fixture.queue.isForeground)
        } finally {
            early.destroy()
            fixture.close()
        }
    }

    @Test fun closingATranslucentActivityOverOneStartedBeforeInitializeKeepsTheForeground() = runBlocking<Unit> {
        val early = Robolectric.buildActivity(Activity::class.java).create().start().resume()
        val fixture = Fixture(initialForeground = true)
        try {
            // B is translucent: A is paused under it, never stopped. The platform order on close:
            // B pauses, A resumes, then B stops.
            early.pause()
            val translucent = fixture.activity()
            translucent.pause()
            early.resume()
            translucent.stop()
            assertTrue("A, started before initialize, is still on screen", fixture.queue.isForeground)
            early.pause().stop()
            assertFalse("Now nothing is started", fixture.queue.isForeground)
        } finally {
            early.destroy()
            fixture.close()
        }
    }

    @Test fun rotationKeepsTheForeground() = runBlocking<Unit> {
        val fixture = Fixture(initialForeground = false)
        try {
            val a = fixture.activity()
            assertTrue(fixture.queue.isForeground)
            a.configurationChange()
            assertTrue("A rotation is no trip to the background", fixture.queue.isForeground)
            a.pause().stop()
            assertFalse(fixture.queue.isForeground)
        } finally { fixture.close() }
    }

    private class Fixture(initialForeground: Boolean) {
        private val previousReporting = GravitySDK.instance.errorReportingEnabled
        private val application = RuntimeEnvironment.getApplication() as Application
        private val key = "background-${UUID.randomUUID()}"
        private val section = "background"
        private val controllers = mutableListOf<ActivityController<Activity>>()
        private val server = HeadlessRecordingServer { _, _ -> 200 to "{}" }
        private val hash = MessageDigest.getInstance("SHA-256")
            .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
        val idle = LinkedBlockingQueue<Any>()
        // The SDK's own outbox registry; this one reports when its loop goes idle.
        val queue = EventOutbox.open(application.applicationInfo.dataDir + ":" + hash) {
            EventOutbox(
                FileEventQueueStore(File(application.noBackupFilesDir, "gravity-events/$hash.json")),
                { OfflineQueueSettings() }, { throw IllegalStateException("nothing is queued") },
                retryClock = { 0L }, jitter = { 0.5 },
            ).also { it.idleWaitForTests = { wait -> idle.put(wait ?: NO_TIMER) } }
        }
        val sdk: GravitySDK
        init {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialForegroundForTests = initialForeground
            server.start()
            GravitySDK.initialize(application, key, section, {})
            sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
        }
        fun activity(): ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java)
            .also { controllers += it }.create().start().resume()

        fun nextIdle(): Any? = idle.poll(5, TimeUnit.SECONDS)

        /** The idle wait the loop settled on, once it stops changing. */
        fun lastIdle(): Any? {
            var last = nextIdle()
            while (true) last = idle.poll(300, TimeUnit.MILLISECONDS) ?: return last
        }

        fun drainIdle() { lastIdle() }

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

    private companion object { val NO_TIMER = Any() }
}
