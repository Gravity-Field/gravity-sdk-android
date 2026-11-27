package ai.gravityfield.gravity_sdk.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toolbar
import androidx.appcompat.app.AppCompatActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnackbarTopOffsetTest {
    @Test fun noBarUsesStatusBarInset() = withActivity { activity, decor ->
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun zeroStatusBarInsetIsAllowed() = withActivity { activity, decor ->
        assertEquals(0, snackbarTopOffsetPx(activity, decor, 0))
    }

    @Test fun visibleToolbarUsesItsBottom() = withActivity { activity, decor ->
        val toolbar = Toolbar(activity)
        decor.addView(toolbar)
        toolbar.layout(0, 0, 300, 150)
        assertEquals(150, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun goneToolbarIgnored() = withActivity { activity, decor ->
        val toolbar = Toolbar(activity)
        decor.addView(toolbar)
        toolbar.layout(0, 0, 300, 150)
        toolbar.visibility = View.GONE
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun bottomAppBarIsIgnored() = withActivity { activity, decor ->
        val themed = androidx.appcompat.view.ContextThemeWrapper(activity,
            com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar)
        val bar = com.google.android.material.bottomappbar.BottomAppBar(themed)
        decor.addView(bar)
        bar.layout(0, decor.height - 80, 300, decor.height)
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun toolbarInLowerHalfIsIgnored() = withActivity { activity, decor ->
        val bar = Toolbar(activity)
        decor.addView(bar)
        bar.layout(0, decor.height - 120, 300, decor.height - 40)
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun scrolledAppBarNeverMovesSnackbarAboveStatusBar() = withActivity { activity, decor ->
        val themed = androidx.appcompat.view.ContextThemeWrapper(activity,
            com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar)
        val bar = com.google.android.material.appbar.AppBarLayout(themed)
        decor.addView(bar)
        bar.layout(0, -100, 300, 30)
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
        bar.layout(0, -180, 300, -10)
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun hiddenAncestorToolbarIgnored() = withActivity { activity, decor ->
        val parent = FrameLayout(activity)
        val toolbar = Toolbar(activity)
        parent.addView(toolbar)
        decor.addView(parent)
        toolbar.layout(0, 0, 300, 150)
        parent.visibility = View.INVISIBLE
        assertEquals(72, snackbarTopOffsetPx(activity, decor, 72))
    }

    @Test fun hiddenActionBarFallsBackToStatusBar() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        controller.setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(FrameLayout(activity))
            requireNotNull(activity.supportActionBar).hide()
            assertEquals(72, snackbarTopOffsetPx(activity, activity.window.decorView as ViewGroup, 72))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun showingActionBarWinsOverOtherToolbar() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat)
        controller.setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(FrameLayout(activity))
            check(requireNotNull(activity.supportActionBar).isShowing)
            val decor = activity.window.decorView as ViewGroup
            val bar = requireNotNull(activity.findViewById<View>(androidx.appcompat.R.id.action_bar))
            bar.layout(0, 0, 300, 80)
            val other = Toolbar(activity)
            decor.addView(other)
            other.layout(0, 0, 300, 180)
            assertEquals(80, snackbarTopOffsetPx(activity, decor, 24))
        } finally { controller.pause().stop().destroy() }
    }

    private fun withActivity(block: (Activity, ViewGroup) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        controller.setup().visible()
        try {
            controller.get().setContentView(FrameLayout(controller.get()))
            block(controller.get(), controller.get().window.decorView as ViewGroup)
        } finally { controller.pause().stop().destroy() }
    }
}
