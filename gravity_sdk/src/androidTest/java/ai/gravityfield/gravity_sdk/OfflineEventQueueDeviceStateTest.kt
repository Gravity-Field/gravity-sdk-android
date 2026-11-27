package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.outbox.PauseKind
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.ActivityManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Queue behaviour that depends on the real Android HTTP stack and process state. */
@RunWith(AndroidJUnit4::class)
class OfflineEventQueueDeviceStateTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** On the JVM a 401 body breaks Ktor (Content-Length mismatch, LOCAL); on Android it must stay CONFIGURATION. */
    @Test fun unauthorizedWithBodyPausesQueueAsConfiguration() = runBlocking<Unit> {
        val server = RecordingServer().also { it.eventStatus = 401; it.start() }
        val reporting = Logger.errorReportingEnabled
        Logger.errorReportingEnabled = false
        try {
            GravitySDK.initialize(context, "unauthorized-${UUID.randomUUID()}", "queue", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.triggerEventNoShow(listOf(CustomEvent("unauthorized", "Unauthorized")),
                PageContext(ContextType.OTHER, emptyList(), "unauthorized"))
            assertEquals(1, server.recorded.count { it.path.endsWith("/event") })
            assertEquals(1, sdk.getPendingDeliveries())
            assertEquals(PauseKind.CONFIGURATION, sdk.eventOutbox.pauseKind())
            sdk.eventOutbox.flush(force = false)
            assertEquals("No resend while the configuration pause lasts", 1,
                server.recorded.count { it.path.endsWith("/event") })
        } finally {
            GravitySDK.instance.clearQueue(); GravitySDK.instance.dispose()
            server.stop(); Logger.errorReportingEnabled = reporting
        }
    }

    /** With a resumed Activity, getMyMemoryState reports a visible process and the queue starts in the foreground. */
    @Test fun queueStartsInForegroundWhileActivityIsShown() = runBlocking<Unit> {
        assertNull(GravitySDK.initialForegroundForTests)
        ActivityScenario.launch(ComponentActivity::class.java).use {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            assertTrue("importance ${info.importance}",
                info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE)
            try {
                GravitySDK.initialize(context, "foreground-${UUID.randomUUID()}", "queue", {})
                assertTrue(GravitySDK.instance.eventOutbox.isForeground)
            } finally {
                GravitySDK.instance.dispose()
            }
        }
    }
}
