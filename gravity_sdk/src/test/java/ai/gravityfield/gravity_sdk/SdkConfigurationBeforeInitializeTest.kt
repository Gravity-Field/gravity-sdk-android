package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SdkConfigurationBeforeInitializeTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val key = "configuration-${UUID.randomUUID()}"
    private val section = "configuration"
    private val page = PageContext(ContextType.OTHER, emptyList(), "configuration")
    private val server = HeadlessRecordingServer { _, _ -> 200 to """{"data":[],"campaigns":[]}""" }
    private val reporting = GravitySDK.instance.errorReportingEnabled

    @Before fun setup() {
        UserIdTestProcess.start()
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
    }

    @After fun cleanup() {
        if (GravitySDK.isInitialized) GravitySDK.instance.dispose()
        UserIdTestProcess.start()
        server.stop()
        GravitySDK.instance.errorReportingEnabled = reporting
    }

    @Test fun proxySetBeforeInitializeReceivesFirstQueuedSend() = runBlocking {
        writeQueuedEvent()
        GravitySDK.instance.setOptions(null, null, "${server.url}/v2")
        initialize()
        awaitQueuedSend()
        assertEquals(listOf("/v2/event"), server.paths)
        assertEquals("stored", JSONObject(server.bodies.single()).getJSONObject("user").getString("custom"))
    }

    @Test fun nullProxyBeforeInitializeMeansDirect() = runBlocking {
        GravitySDK.instance.setOptions(Options(isReturnUserInfo = true), ContentSettings(skusOnly = true), server.url)
        GravitySDK.instance.setOptions(null, null, null)
        initialize()
        assertNull(GravitySDK.instance.proxyUrl)
        assertEquals(Options(), SdkConfiguration.snapshot.options)
        assertEquals(ContentSettings(), SdkConfiguration.snapshot.contentSettings)
        // Install only the loopback route to observe the default options without a real request.
        GravitySDK.instance.setOptions(null, null, server.url)
        assertChooseSettings(returnUserInfo = false, skusOnly = false)
    }

    @Test fun repeatedInitializeKeepsOptions() = runBlocking {
        initialize()
        GravitySDK.instance.setOptions(Options(isReturnUserInfo = true), ContentSettings(skusOnly = true), server.url)
        initialize()
        assertChooseSettings(returnUserInfo = true, skusOnly = true)
    }

    @Test fun instanceReferenceSavedBeforeInitializeWorksAfter() = runBlocking {
        val saved = GravitySDK.instance
        initialize()
        saved.setOptions(Options(isReturnUserInfo = true), ContentSettings(skusOnly = true), server.url)
        assertChooseSettings(returnUserInfo = true, skusOnly = true)
    }

    @Test fun concurrentSetOptionsDuringInitializeIsNotLost() = runBlocking {
        writeQueuedEvent()
        GravitySDK.instance.setOptions(null, null, "${server.url}/initial")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val initializingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? {
                if (name == Context.CONNECTIVITY_SERVICE) {
                    // startDeliveryRuntime runs after publication and before routeChanged.
                    check(GravitySDK.isInitialized)
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return super.getSystemService(name)
            }
        }
        val initializer = thread {
            try { initialize(initializingContext) } catch (error: Throwable) { failure.set(error) }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val writer = thread {
                try {
                    repeat(20) {
                        GravitySDK.instance.setOptions(Options(isReturnUserInfo = it == 19),
                            ContentSettings(skusOnly = it == 19), "${server.url}/v2-$it")
                    }
                } catch (error: Throwable) { failure.set(error) }
            }
            writer.join(5000)
            assertFalse(writer.isAlive)
        } finally {
            release.countDown()
            initializer.join(5000)
        }
        failure.get()?.let { throw it }
        assertFalse(initializer.isAlive)
        assertFalse("initialize must keep the last route recorded by setOptions",
            GravitySDK.instance.eventOutbox.routeChanged("${server.url}/v2-19"))
        awaitQueuedSend()
        assertEquals("/v2-19/event", server.paths.first())
        assertEquals("${server.url}/v2-19", GravitySDK.instance.proxyUrl)
        assertEquals(Options(isReturnUserInfo = true), SdkConfiguration.snapshot.options)
        assertEquals(ContentSettings(skusOnly = true), SdkConfiguration.snapshot.contentSettings)
        assertChooseSettings(returnUserInfo = true, skusOnly = true)
    }

    private fun initialize(storageContext: Context = context) {
        GravitySDK.initialize(storageContext, key, section, {})
    }

    private fun writeQueuedEvent() {
        val hash = MessageDigest.getInstance("SHA-256").digest((key + "\u0000" + section).toByteArray())
            .joinToString("") { "%02x".format(it) }
        FileEventQueueStore(File(context.noBackupFilesDir, "gravity-events/$hash.json")).write(listOf(
            QueuedEvent(body = """{"sec":"configuration","user":{"custom":"stored","ses":"session"},"data":[],"options":{}}""",
                createdAtMillis = System.currentTimeMillis()),
        ))
    }

    private suspend fun awaitQueuedSend() = withTimeout(5000) {
        while (GravitySDK.instance.getPendingDeliveries() != 0) delay(10)
    }

    private suspend fun assertChooseSettings(returnUserInfo: Boolean, skusOnly: Boolean) {
        GravitySDK.instance.getContentBySelector("slot", page)
        val body = JSONObject(server.bodies.last())
        assertTrue(server.paths.last().endsWith("/choose"))
        assertEquals(returnUserInfo, body.getJSONObject("options").getBoolean("isReturnUserInfo"))
        assertEquals(skusOnly, body.getJSONArray("data").getJSONObject(0).getJSONObject("option").getBoolean("skusOnly"))
    }
}
