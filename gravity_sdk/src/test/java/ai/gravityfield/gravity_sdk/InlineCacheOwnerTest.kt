package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.network.ContentResponse
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InlineCacheOwnerTest {
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun anOlderSdkReferenceCannotLeaveAnotherUsersViewContentAvailable() = check(false)
    @Test fun anOlderSdkReferenceCannotLeaveAnotherUsersListContentAvailable() = check(true)
    private fun check(list: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.instance.setOptions(null, null, "http://127.0.0.1:9")
        GravitySDK.initialize(context, "owner-local", "owner-local", {})
        val old = GravitySDK.instance
        old.setUser("first", "session")
        GravitySDK.initialize(context, "owner-local", "owner-local", {})
        val current = GravitySDK.instance
        current.setUser("first", "session")
        val page = PageContext(ContextType.OTHER, emptyList(), "/owner")
        val response = InlineViewCache(ContentResponse(User(uid = "first-data"), emptyList()))
        try {
            if (list) current.putInlineListViewCache("slot", page, response, current.userIdentitySnapshot())
            else current.putInlineViewCache("slot", page, response, current.userIdentitySnapshot())
            assertSame(response, if (list) current.getInlineListViewCache("slot", page) else current.getInlineViewCache("slot", page))
            old.setUser("second", "session")
            assertNull("Inline caches must reject the previous user's data even through an older SDK reference",
                if (list) current.getInlineListViewCache("slot", page) else current.getInlineViewCache("slot", page))
        } finally { current.dispose() }
    }
}
