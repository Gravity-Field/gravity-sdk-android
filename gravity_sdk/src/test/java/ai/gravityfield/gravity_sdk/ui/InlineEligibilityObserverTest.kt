package ai.gravityfield.gravity_sdk.ui

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InlineEligibilityObserverTest {
    @Test fun resumeWithoutADrawNotifiesAndCleanupRemovesTheObserver() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.STARTED
        val view = View(RuntimeEnvironment.getApplication()).apply { setViewTreeLifecycleOwner(owner) }
        var notifications = 0
        val remove = observeInlineEligibility(view) { notifications++ }
        assertEquals(1, owner.registry.observerCount)
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(1, notifications)
        owner.registry.currentState = Lifecycle.State.STARTED
        remove()
        assertEquals(0, owner.registry.observerCount)
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(1, notifications)
    }

    @Test fun focusWithoutADrawNotifiesAndCleanupRemovesTheListener() {
        val view = View(RuntimeEnvironment.getApplication())
        var notifications = 0
        val remove = observeInlineEligibility(view) { notifications++ }
        val dispatch = view.viewTreeObserver.javaClass.getDeclaredMethod("dispatchOnWindowFocusChange", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        dispatch.invoke(view.viewTreeObserver, false)
        assertEquals(0, notifications)
        dispatch.invoke(view.viewTreeObserver, true)
        assertEquals(1, notifications)
        remove()
        dispatch.invoke(view.viewTreeObserver, true)
        assertEquals(1, notifications)
    }

    @Test @Config(sdk = [35]) fun windowVisibilityWithoutADrawNotifiesAndCleanupRemovesTheListener() {
        val view = View(RuntimeEnvironment.getApplication())
        var notifications = 0
        val remove = observeInlineEligibility(view) { notifications++ }
        val dispatch = view.viewTreeObserver.javaClass.getDeclaredMethod("dispatchOnWindowVisibilityChange", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        dispatch.invoke(view.viewTreeObserver, View.INVISIBLE)
        assertEquals(0, notifications)
        dispatch.invoke(view.viewTreeObserver, View.VISIBLE)
        assertEquals(1, notifications)
        remove()
        dispatch.invoke(view.viewTreeObserver, View.VISIBLE)
        assertEquals(1, notifications)
    }
}
