package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OfflineQueueConnectivityTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test fun networkAvailableImmediatelyResumesNetworkFailureWithoutAnotherRequest() = runBlocking<Unit> {
        val online = AtomicBoolean(false)
        val server = HeadlessRecordingServer { _, _ ->
            if (online.get()) 200 to """{"campaigns":[]}""" else null
        }.also { it.start() }
        val reporting = GravitySDK.instance.errorReportingEnabled
        GravitySDK.instance.errorReportingEnabled = false
        try {
            GravitySDK.initialize(RuntimeEnvironment.getApplication(), "connectivity-${UUID.randomUUID()}", "queue", {})
            val sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            sdk.setUser("original", "session")
            sdk.triggerEventNoShow(listOf(CustomEvent("offline", "Offline")), PageContext(ContextType.OTHER, emptyList(), "offline"))
            assertEquals(1, sdk.getPendingDeliveries())
            online.set(true)
            val callback = GravitySDK::class.java.getDeclaredField("networkCallback").apply { isAccessible = true }
                .get(sdk) as ConnectivityManager.NetworkCallback
            callback.onAvailable(Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(42))
            // Network retry backoff is at least four seconds. A connectivity callback must wake it immediately.
            withTimeout(1500) {
                while (sdk.getPendingDeliveries() != 0) delay(10)
            }
        } finally {
            GravitySDK.instance.dispose()
            server.stop()
            GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
