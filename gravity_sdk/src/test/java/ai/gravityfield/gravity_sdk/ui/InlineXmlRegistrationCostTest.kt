package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.ChooseSdkHarness
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.network.ContentResponse
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InlineXmlRegistrationCostTest {
    private class Owner : SavedStateRegistryOwner, ViewModelStoreOwner {
        override val lifecycle = LifecycleRegistry(this)
        override val viewModelStore = ViewModelStore()
        val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = controller.savedStateRegistry
        init { controller.performAttach(); controller.performRestore(null); lifecycle.currentState = Lifecycle.State.CREATED }
        fun close() { lifecycle.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }

    @Test fun registrationRetriesAfterStateSaving() {
        val owner = Owner()
        try {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            val provider = InlineXmlRecreationProvider.install(owner)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            assertSame(provider, InlineXmlRecreationProvider.install(owner))
            val state = Bundle().also(owner.controller::performSave)
            val classes = state.getBundle("androidx.lifecycle.BundlableSavedStateRegistry.key")
                ?.getBundle("androidx.savedstate.Restarter")?.getStringArrayList("classes_to_restore").orEmpty()
            assertTrue("The same provider must retry registering cleanup on the next start: state=$state classes=$classes", classes.contains(InlineXmlRegistryRecreation::class.java.name))
        } finally { owner.close() }
    }

    @Test fun freshUniqueIdDoesNotWalkTheWindow() = noWalk(8001)
    @Test fun freshAnonymousSelectionDoesNotWalkTheWindow() = noWalk(View.NO_ID)

    @Test fun sdkCachePrecedesBackupAndSharesItsClaims() {
        ChooseSdkHarness().use { harness ->
            val key = InlineXmlSelection(false, InlineRecreationSelection("slot", ChooseSdkHarness.PAGE, null))
            val identity = harness.sdk.inlineUserIdentitySnapshot()
            val cached = InlineViewCache(ContentResponse(null, emptyList()))
            assertTrue(cached.singleVisibility.claimOrdinaryImpression())
            val product = ProductImpressionIdentity.SlotId("seen")
            cached.singleVisibility.productAnalytics("single").gridProducts("root").add(product)
            harness.sdk.putInlineViewCache("slot", ChooseSdkHarness.PAGE, cached, identity)
            val owner = Owner()
            try {
                val old = InlineRecreationEntry(key.selection, identity.inlineIdentityVersion).apply { record(cached.content, identity.inlineIdentityVersion) }
                val model = InlineXmlRecreationModel().apply { loads["old"] = InlineXmlLoad("old", key, old) }
                val provider = InlineXmlRecreationProvider(model, listOf("old"))
                owner.savedStateRegistry.registerSavedStateProvider("ai.gravityfield.inline.xml", provider)
                val context = ApplicationProvider.getApplicationContext<Context>()
                val attributes = Robolectric.buildAttributeSet().addAttribute(R.attr.selector, "\"slot\"").build()
                val view = GravityInlineView(context, attributes).apply { init(ChooseSdkHarness.PAGE); setViewTreeSavedStateRegistryOwner(owner) }
                assertNull(InlineXmlRecreationBinding().recover(view, key, identity.inlineIdentityVersion))
                assertTrue(model.loads.isEmpty())
                val accepted = InlineRecreationEntry(key.selection, identity.inlineIdentityVersion)
                accepted.record(cached.content, identity.inlineIdentityVersion, cached.singleVisibility)
                assertFalse(accepted.claimImpression())
                assertFalse(accepted.productAnalytics.gridProducts("root").add(product))
            } finally { owner.close() }
        }
    }

    private fun noWalk(id: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val owner = Owner()
        val root = object : FrameLayout(context) {
            var visits = 0
            override fun getChildAt(index: Int): View? { visits++; return super.getChildAt(index) }
        }
        root.setViewTreeLifecycleOwner(owner)
        root.setViewTreeSavedStateRegistryOwner(owner)
        repeat(1500) { root.addView(View(context)) }
        val attributes = Robolectric.buildAttributeSet().addAttribute(R.attr.selector, "\"slot\"").build()
        val view = GravityInlineView(context, attributes).apply { this.id = id }
        root.addView(view)
        root.visits = 0
        val binding = InlineXmlRecreationBinding()
        try {
            binding.attach(view, view.xmlRecreationSelection())
            assertEquals("There is no restored candidate that could need an inventory", 0, root.visits)
        } finally { binding.detach(view); owner.close() }
    }
}
