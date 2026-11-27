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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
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

/** What lifts the configuration pause through the public API (row 6, decision 1, P5). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueConfigurationPauseTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    private val application = RuntimeEnvironment.getApplication() as Application
    private var previousReporting = false
    private val keyA = "config-a-${UUID.randomUUID()}"
    private val keyB = "config-b-${UUID.randomUUID()}"
    private val section = "config"
    private var tick = 0L
    private val hits = AtomicInteger()
    private val status = AtomicInteger(401)
    private val server = HeadlessRecordingServer { path, _ ->
        // No body with a 401: the JVM's HttpURLConnection drops it, which Ktor reports as a length mismatch.
        if (path.endsWith("/event")) { hits.incrementAndGet(); status.get().let { it to if (it == 401) "" else "{}" } }
        else 200 to "{}"
    }
    private val queueA = register(keyA)
    private val queueB = register(keyB)

    @Before fun setup() {
        previousReporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        server.start()
        GravitySDK.initialize(application, keyA, section, {})
        GravitySDK.instance.setOptions(null, null, server.url)
    }

    @After fun cleanup() = runBlocking {
        try {
            GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings()
            queueA.clear(); queueB.clear()
            GravitySDK.instance.dispose()
        } finally {
            server.stop()
            GravitySDK.instance.errorReportingEnabled = previousReporting
        }
    }

    /** The SDK's own registry entry for [key], with test time so no real deadline can pass. */
    private fun register(key: String): EventOutbox {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest((key + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
        val repo = GravityRepository.instance
        val sessions = GravityRepository.sessionManager
        return EventOutbox.open(application.applicationInfo.dataDir + ":" + hash) {
            EventOutbox(
                FileEventQueueStore(File(application.noBackupFilesDir, "gravity-events/$hash.json")),
                { GravitySDK.instance.offlineQueueSettings }, { repo.sendQueuedEvent(it, key) },
                withIdentity = { entry, action ->
                    sessions.withEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion, action)
                },
                replay = { entry, resolve -> repo.sendDeferredEvent(entry, key, resolve) },
                retryClock = { tick }, jitter = { 0.5 },
            )
        }
    }

    private suspend fun raise(queue: EventOutbox, expected: PauseKind) {
        assertNull(GravitySDK.instance.triggerEventNoShow(listOf(CustomEvent("outage", "Outage")),
            PageContext(ContextType.OTHER, emptyList(), "config")))
        queue.flush(force = false)
        assertEquals(1, hits.get())
        assertEquals(expected, queue.pauseKind())
        assertEquals(1, GravitySDK.instance.getPendingDeliveries())
    }

    @Test fun initializeWithAnotherKeyLiftsPauseOfReturningNamespace() = runBlocking {
        raise(queueA, PauseKind.CONFIGURATION)
        status.set(200)
        GravitySDK.initialize(application, keyB, section, {})
        assertEquals("initialize keeps the proxyUrl", server.url, GravitySDK.instance.proxyUrl)
        queueA.flush(force = false)
        assertEquals("Another namespace's initialize does not touch A's pause", 1, hits.get())
        GravitySDK.initialize(application, keyA, section, {})
        queueA.flush(force = false)
        assertEquals("A's entry is sent without waiting", 2, hits.get())
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())
    }

    @Test fun repeatedInitializeWithSameKeyKeepsPauseAndOneLoop() = runBlocking {
        raise(queueA, PauseKind.CONFIGURATION)
        status.set(200)
        repeat(5) {
            GravitySDK.initialize(application, keyA, section, {})
            assertEquals(server.url, GravitySDK.instance.proxyUrl)
            GravitySDK.instance.setOptions(null, null, server.url)
        }
        queueA.flush(force = false)
        Thread.sleep(200)
        assertEquals("No /event before the pause ends", 1, hits.get())
        assertEquals(PauseKind.CONFIGURATION, queueA.pauseKind())
        assertEquals(60_000L, queueA.pauseRemainingMillis())
        assertEquals("One Application callback", 1, foregroundCallbacks())
        val connectivity = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertEquals("One network callback", 1, Shadows.shadowOf(connectivity).networkCallbacks.size)
        tick = 60_000
        queueA.flush(force = false)
        assertEquals(2, hits.get())
    }

    @Test fun proxyUrlChangeLiftsConfigurationAndNetworkPauseOnly() = runBlocking {
        raise(queueA, PauseKind.CONFIGURATION)
        GravitySDK.instance.setOptions(null, null, server.url)
        queueA.flush(force = false)
        assertEquals("The same proxyUrl again lifts nothing", 1, hits.get())
        status.set(503)
        GravitySDK.instance.setOptions(null, null, "${server.url}/other")
        queueA.flush(force = false)
        assertEquals("A new proxyUrl lifts the configuration pause", 2, hits.get())
        assertEquals(PauseKind.SERVER, queueA.pauseKind())
        GravitySDK.instance.setOptions(null, null, server.url)
        queueA.flush(force = false)
        assertEquals("A new proxyUrl keeps a server pause", 2, hits.get())

        tick += queueA.pauseRemainingMillis()
        status.set(499)
        queueA.flush(force = false)
        assertEquals(3, hits.get())
        assertEquals(PauseKind.NETWORK, queueA.pauseKind())
        status.set(200)
        GravitySDK.instance.setOptions(null, null, "${server.url}/third")
        queueA.flush(force = false)
        assertEquals("A new proxyUrl lifts a network pause", 4, hits.get())
        assertEquals(0, GravitySDK.instance.getPendingDeliveries())
    }

    @Test fun settingsSetterDoesNotLiftServerPause() = runBlocking {
        status.set(503)
        raise(queueA, PauseKind.SERVER)
        GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings(maxEntries = 100)
        queueA.flush(force = false)
        Thread.sleep(200)
        assertEquals("No send before 5_000", 1, hits.get())
        assertEquals(PauseKind.SERVER, queueA.pauseKind())
    }

    private fun foregroundCallbacks(): Int {
        val field = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks").apply { isAccessible = true }
        val callbacks = synchronized(field.get(application)!!) { (field.get(application) as ArrayList<*>).toList() }
        return callbacks.count { it!!.javaClass.name.startsWith(GravitySDK::class.java.name) }
    }
}
