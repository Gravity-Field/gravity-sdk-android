package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.HeadlessRecordingServer
import ai.gravityfield.gravity_sdk.UserIdTestProcess
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.outbox.QueueReport
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.session.UserIdStorage
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ErrorReportingSwitchTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val errors = HeadlessRecordingServer { _, _ -> 200 to "{}" }
    private val storage = Storage()
    private val sanitizations = AtomicInteger()
    private val limiter = ErrorReportLimiter(sanitize = { text, limit ->
        sanitizations.incrementAndGet()
        ErrorReportSanitizer.sanitizeText(text, limit)
    })
    private val repo = GravityRepository(SessionManager(storage), section = { "switch" },
        device = { Device("fixture", "device", null, null) }, errorReportLimiter = limiter,
        errorEndpoint = { "${errors.url}/error" })
    private val reporting = GravitySDK.instance.errorReportingEnabled
    private val logLevel = Logger.logLevel
    private val reportTarget = Logger.reportTarget

    @Before fun setup() {
        UserIdTestProcess.start()
        errors.start()
        GravitySDK.instance.errorReportingEnabled = true
        Logger.configure(LogLevel.DEBUG)
        Logger.reportTarget = { repo }
        ShadowLog.clear()
    }

    @After fun cleanup() = runBlocking {
        storage.release?.complete(Unit)
        settleReports()
        if (GravitySDK.isInitialized) GravitySDK.instance.dispose()
        UserIdTestProcess.start()
        setReporting(true)
        GravitySDK.instance.errorReportingEnabled = reporting
        Logger.configure(logLevel)
        Logger.reportTarget = reportTarget
        errors.stop()
    }

    @Test fun disabledErrorsQueueReportsAndTlsKeepLogsWithoutSpendingBudget() = runBlocking {
        setReporting(false)
        repeat(11) {
            Logger.e("Switch", "generic failure", IllegalStateException("fixture"), sendToBack = true)
            repo.reportEventQueue(QueueReport.Unreadable(1, 0))
            Logger.e("Switch", "TLS failure", SSLHandshakeException("fixture"), sendToBack = true)
        }
        settleReports()
        assertTrue(errors.paths.isEmpty())
        assertEquals(0, sanitizations.get())
        assertEquals(0, storage.reads.get())
        val logs = ShadowLog.getLogs().map { it.msg }
        assertTrue(logs.any { "[Switch] generic failure" in it })
        assertTrue(logs.any { "[Switch] TLS failure" in it })
        assertTrue(logs.any { "[EventQueue] Event queue entries unreadable" in it })

        setReporting(true)
        Logger.send("[Switch] generic failure", "")?.join()
        repo.reportEventQueue(QueueReport.Unreadable(1, 0))?.join()
        Logger.send("[Switch] TLS failure", "", cause = SSLHandshakeException("fixture"))?.join()
        for (suffix in 'a'..'g') repo.sendErrorMessage("[Switch] budget-$suffix", "")
        assertEquals("All ten attempts remain available after re-enabling", 10, errors.paths.size)
        assertEquals(listOf("error", "error", "warning"), errors.bodies.take(3).map { JSONObject(it).getString("level") })
    }

    @Test fun disabledDirectSendReturnsBeforeLimiterAndIdentity() = runBlocking {
        setReporting(false)
        storage.release = CompletableDeferred()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { repo.sendErrorMessage("[Switch] direct", "") }
        try {
            assertTrue("A disabled send must not wait for identity", pending.isCompleted)
            assertEquals(0, sanitizations.get())
            assertEquals(0, storage.reads.get())
            assertTrue(errors.paths.isEmpty())
        } finally { storage.release?.complete(Unit); pending.cancelAndJoin() }
        setReporting(true)
        repo.sendErrorMessage("[Switch] direct", "")
        assertEquals(1, errors.paths.size)
    }

    @Test fun disabledReportDoesNotRunItsDeliveryBlock() = runBlocking {
        setReporting(false)
        var delivered = false
        val job = Logger.report { delivered = true }
        job?.join()
        assertNull(job)
        assertFalse(delivered)
        setReporting(true)
        settleReports()
        assertFalse("Disabled reports are not buffered", delivered)
    }

    @Test fun reportWaitingForIdentityStopsIfDisabledBeforeTransport() = runBlocking {
        setReporting(true)
        storage.release = CompletableDeferred()
        val pending = async { repo.sendErrorMessage("[Switch] deferred", "") }
        try {
            withTimeout(5000) { storage.entered.await() }
            setReporting(false)
            storage.release?.complete(Unit)
            withTimeout(5000) { pending.await() }
            assertTrue(errors.paths.isEmpty())
            setReporting(true)
            repo.sendErrorMessage("[Switch] deferred", "")
            assertEquals("The skipped send did not mark the type delivered", 1, errors.paths.size)
        } finally { storage.release?.complete(Unit); pending.cancelAndJoin() }
    }

    @Test fun switchBeforeInitializeSurvivesRepeatedInitializeAndQueueReports() = runBlocking {
        setReporting(false)
        val context = RuntimeEnvironment.getApplication()
        val key = "switch-${UUID.randomUUID()}"
        val section = "switch"
        val hash = MessageDigest.getInstance("SHA-256").digest((key + "\u0000" + section).toByteArray())
            .joinToString("") { "%02x".format(it) }
        File(context.noBackupFilesDir, "gravity-events/$hash.json").apply { parentFile?.mkdirs(); writeText("unreadable") }
        repeat(2) {
            GravitySDK.initialize(context, key, section, {})
            assertFalse(GravitySDK.instance.errorReportingEnabled)
            assertEquals(0, GravitySDK.instance.getPendingDeliveries())
            GravitySDK.instance.setOptions(null, null, null)
            assertFalse(GravitySDK.instance.errorReportingEnabled)
            repo.reportEventQueue(QueueReport.Unreadable(1, 0))?.join()
            repo.sendErrorMessage("[Switch] direct queue diagnostic", "")
        }
        settleReports()
        assertTrue(errors.paths.isEmpty())
        assertEquals(0, sanitizations.get())
        assertEquals(0, storage.reads.get())
    }

    private fun setReporting(enabled: Boolean) {
        GravitySDK.instance.errorReportingEnabled = enabled
    }

    private suspend fun settleReports() {
        val scope = Logger::class.java.getDeclaredField("ioScope").apply { isAccessible = true }.get(Logger) as CoroutineScope
        withTimeout(5000) { requireNotNull(scope.coroutineContext[Job]).children.toList().joinAll() }
    }

    private class Storage : UserIdStorage {
        val reads = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        var release: CompletableDeferred<Unit>? = null
        override val isReady get() = release?.isCompleted != false
        override suspend fun awaitReady() { entered.complete(Unit); release?.await() }
        override fun read(): String { reads.incrementAndGet(); return "uid" }
        override fun write(uid: String) = Unit
        override fun remove() = Unit
    }
}
