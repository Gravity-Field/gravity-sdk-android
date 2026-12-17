package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.network.ContentResponse
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.junit.Assert.assertEquals
import org.junit.Test

class InlineProductAnalyticsStateTest {
    @Test fun aNewUsersClaimsInvalidateTheirCompositionLocalProvider() {
        val entry = InlineRecreationCache().entry("token", InlineRecreationSelection("slot", PageContext(ContextType.OTHER, emptyList(), "/page"), null), 1)
        val response = ContentResponse(null, emptyList())
        entry.record(response, 1)
        var invalidations = 0
        val observer = SnapshotStateObserver { it() }
        observer.start()
        try {
            observer.observeReads(Unit, { invalidations++ }) { entry.productAnalytics }
            Snapshot.withMutableSnapshot { entry.record(response.copy(), 2) }
            assertEquals("The provider must publish the new user's claims even for equal content", 1, invalidations)
        } finally { observer.stop(); observer.clear() }
    }
}
