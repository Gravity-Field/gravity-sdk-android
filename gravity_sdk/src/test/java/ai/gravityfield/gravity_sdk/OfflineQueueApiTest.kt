package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import org.junit.Assert.*
import org.junit.Test

class OfflineQueueApiTest {
    @Test fun eventQueueHasPublicLifecycleAndCountApis() {
        for (name in listOf("flushQueue", "clearQueue", "getPendingDeliveries")) {
            assertTrue("Missing offline event queue API: $name", GravitySDK::class.java.methods.any { it.name == name })
        }
    }

    @Test fun invalidSettingsThrowInEveryBuild() {
        assertThrows(IllegalArgumentException::class.java) { OfflineQueueSettings(maxEntries = 0) }
        assertThrows(IllegalArgumentException::class.java) { OfflineQueueSettings(maxAgeMillis = 0) }
        assertThrows(IllegalArgumentException::class.java) { OfflineQueueSettings(maxEntries = -1) }
        assertThrows(IllegalArgumentException::class.java) { OfflineQueueSettings(maxAgeMillis = -1) }
        val before = GravitySDK.instance.offlineQueueSettings
        runCatching { GravitySDK.instance.offlineQueueSettings = OfflineQueueSettings(maxEntries = -1) }
        assertEquals(before, GravitySDK.instance.offlineQueueSettings)
    }

    /** В3: a plain class until the first release: value equality, no copy or componentN. */
    @Test fun settingsArePlainClassWithValueEquality() {
        val methods = OfflineQueueSettings::class.java.methods.map { it.name }
        assertTrue(methods.toString(), methods.none { it == "copy" || it.startsWith("component") })
        assertEquals(OfflineQueueSettings(), OfflineQueueSettings())
        assertEquals(OfflineQueueSettings().hashCode(), OfflineQueueSettings().hashCode())
        assertEquals(OfflineQueueSettings(false, 10, 1_000L), OfflineQueueSettings(enabled = false, maxEntries = 10, maxAgeMillis = 1_000L))
        assertNotEquals(OfflineQueueSettings(), OfflineQueueSettings(enabled = false))
        assertNotEquals(OfflineQueueSettings(), OfflineQueueSettings(maxEntries = 10))
        assertNotEquals(OfflineQueueSettings(), OfflineQueueSettings(maxAgeMillis = 10))
        assertEquals("OfflineQueueSettings(enabled=true, maxEntries=500, maxAgeMillis=604800000)", OfflineQueueSettings().toString())
        val custom = OfflineQueueSettings(enabled = false, maxEntries = 3, maxAgeMillis = 4L)
        assertEquals(Triple(false, 3, 4L), Triple(custom.enabled, custom.maxEntries, custom.maxAgeMillis))
    }
}
