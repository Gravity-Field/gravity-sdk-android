package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.ProductFilter
import ai.gravityfield.gravity_sdk.models.Slot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StableInitializationTest {
    @Test fun newActivityInstancesUseTheSameFilterAndKeepAcceptingProducts() {
        // Exercise the actual initialization argument without launching the demo or its backend.
        val getter = MainActivity::class.java.getDeclaredMethod("getInitializationProductFilter").apply { isAccessible = true }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val first = getter.invoke(MainActivity()) as ProductFilter
            val recreated = getter.invoke(MainActivity()) as ProductFilter
            assertSame("An Activity recreation must not replace the SDK product filter", first, recreated)
            for (price in listOf("82990", "100", "")) {
                assertTrue(recreated(Slot(mapOf("price" to price), false, 1, "slot", null)))
            }
        }
    }
}
