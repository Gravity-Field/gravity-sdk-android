package ai.gravityfield.gravity_sdk

import org.junit.Assert.*
import org.junit.Test

class OfflineQueueApiTest {
    @Test fun eventQueueHasPublicLifecycleAndCountApis() {
        for (name in listOf("flushQueue", "clearQueue", "getPendingDeliveries")) {
            assertTrue("Missing offline event queue API: $name", GravitySDK::class.java.methods.any { it.name == name })
        }
    }
}
