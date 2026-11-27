package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.ErrorReportLimiter
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.utils.Logger
import android.app.Application
import io.ktor.client.HttpClient
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Rule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A6 (decision В1) through the public API: in a process other than the app's main one an event
 * gets one online attempt and the queue files of the main process are not read, written or removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueProcessWireTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val application = RuntimeEnvironment.getApplication() as Application
    private val key = "process-${UUID.randomUUID()}"
    private val section = "process"
    private val reports = CopyOnWriteArrayList<JSONObject>()
    private val server = HeadlessRecordingServer { path, body ->
        when (path) {
            "/error" -> { reports += body; 200 to "{}" }
            "/event" -> 503 to "{}"
            else -> 200 to "{}"
        }
    }
    private var previousReporting = false
    private var reportRepository: GravityRepository? = null
    private val directory get() = File(application.noBackupFilesDir, "gravity-events")
    private val queueFile get() = File(directory, "${hash(key + "\u0000" + section)}.json")
    private val interruptedWrite get() = File(queueFile.path + ".tmp")
    // An expired file of another namespace: the main process's read would delete it.
    private val staleOther get() = File(directory, "${hash("other-${UUID.randomUUID()}")}.json")

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = true
        server.start()
        val target = GravityRepository(errorReportLimiter = ErrorReportLimiter(), errorEndpoint = { "${server.url}/error" })
        reportRepository = target
        Logger.reportTarget = { target }
        GravitySDK.processNameForTests = application.applicationInfo.processName + ":push"
    }

    @After fun cleanup() {
        try {
            if (GravitySDK.isInitialized) GravitySDK.instance.dispose()
        } finally {
            GravitySDK.processNameForTests = null
            Logger.reportTarget = { GravityRepository.instance }
            GravitySDK.instance.errorReportingEnabled = previousReporting
            reportRepository?.let(::closeClients)
            server.stop()
            directory.listFiles()?.forEach { it.delete() }
        }
    }

    @Test fun secondaryProcessSendsOnlineWithoutTouchingQueueFile() = runBlocking {
        val now = System.currentTimeMillis()
        directory.mkdirs()
        // Two entries the main process queued (one dated in the future, which a read would
        // clamp) and a damaged one, which a read would drop from the file.
        val stored = """[{"id":"a","body":"{\"queued\":1}","createdAtMillis":$now},""" +
            """{"id":"b","body":"{\"queued\":2}","createdAtMillis":${now + 86_400_000L}},{"id":7}]"""
        queueFile.writeText(stored)
        val original = queueFile.readBytes()
        interruptedWrite.writeText("[]")
        val other = staleOther.apply { writeText("[]"); setLastModified(now - 30L * 86_400_000L) }

        GravitySDK.initialize(application, key, section, {})
        GravitySDK.instance.setOptions(null, null, server.url)
        assertNull(GravitySDK.instance.triggerEventNoShow(listOf(CustomEvent("push", "Push")),
            PageContext(ContextType.OTHER, emptyList(), "process")))
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())
        GravitySDK.instance.flushQueue()
        GravitySDK.instance.clearQueue()
        Thread.sleep(300)

        assertEquals("One online attempt, no queued entry sent", 1, server.paths.count { it == "/event" })
        assertFalse(server.bodies.any { it.contains("queued") })
        assertArrayEquals("The main process's file is byte-identical", original, queueFile.readBytes())
        assertTrue("Its interrupted write is not removed", interruptedWrite.exists())
        assertTrue("Other namespaces are not removed", other.exists())
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())

        // The failure is reported by the rules for an event outside the queue (row 14).
        withTimeout(10_000) { while (reports.isEmpty()) delay(10) }
        delay(300)
        assertEquals(listOf("[EventQueue] Event delivery failed: HTTP 503"), reports.map { it.getString("message") })
    }

    @Test fun secondaryProcessWritesNoQueueFile() = runBlocking {
        GravitySDK.initialize(application, key, section, {})
        GravitySDK.instance.setOptions(null, null, server.url)
        assertNull(GravitySDK.instance.triggerEventNoShow(listOf(CustomEvent("push", "Push")),
            PageContext(ContextType.OTHER, emptyList(), "process")))
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())
        assertEquals(1, server.paths.count { it == "/event" })
        assertFalse(queueFile.exists())
        assertFalse(interruptedWrite.exists())
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun closeClients(repo: GravityRepository) {
        for (field in GravityRepository::class.java.declaredFields) {
            field.isAccessible = true
            val value = field.get(repo)
            if (value is HttpClient) value.close()
            if (value is Lazy<*> && value.isInitialized()) (value.value as? HttpClient)?.close()
        }
    }
}
