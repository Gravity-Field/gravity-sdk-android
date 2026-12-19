package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.*
import ai.gravityfield.gravity_sdk.utils.*
import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
// Use the target-SDK sandbox so Compose globals cannot retain another test class's Choreographer.
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
class SnackbarEventsTest {
    @get:Rule val sdkConfiguration = SdkConfigurationRule()

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun modalEmptyPictureStepWithoutPadding() = pictureStep(DeliveryMethod.MODAL, false, false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun modalEmptyPictureStepWithPadding() = pictureStep(DeliveryMethod.MODAL, true, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun modalUnknownPictureStepStillOpens() = pictureStep(DeliveryMethod.MODAL, false, true, unknown = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun sheetEmptyPictureStepWithoutPadding() = pictureStep(DeliveryMethod.BOTTOM_SHEET, false, false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun sheetEmptyPictureStepWithPadding() = pictureStep(DeliveryMethod.BOTTOM_SHEET, true, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun sheetUnknownPictureStepStillOpens() = pictureStep(DeliveryMethod.BOTTOM_SHEET, false, true, unknown = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun fullscreenEmptyPictureStepWithoutPadding() = pictureStep(DeliveryMethod.FULL_SCREEN, false, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun fullscreenEmptyPictureStepWithPadding() = pictureStep(DeliveryMethod.FULL_SCREEN, true, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun fullscreenUnknownPictureStepStillOpens() = pictureStep(DeliveryMethod.FULL_SCREEN, false, true, unknown = true)
    private fun pictureStep(delivery: DeliveryMethod, padded: Boolean, accepted: Boolean, unknown: Boolean = false) = runBlocking {
        for (close in listOf(false, true)) {
            val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true, closeOnClick = close, targetTransform = { target ->
                target.copy(deliveryMethod = delivery, variables = Variables.fromJson(mapOf(
                    "elements" to if (unknown) listOf(mapOf("type" to "future")) else emptyList<Any>(),
                    "frameUI" to mapOf("container" to mapOf("style" to mapOf(
                        "backgroundImage" to "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=",
                        "padding" to mapOf("top" to if (padded) 8 else 0, "bottom" to if (padded) 4 else 0))))))) })
            try {
                h.show(); h.drawModalStep(); h.clickAction(inDialog = true, finishClosing = false)
                h.awaitTrackingJobs(); h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
                val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }.get(h.sdk) as InAppPresentationRegistry
                assertEquals("Picture target acceptance", accepted, registry.contains("step-two"))
                assertEquals("A skipped target honors closeOnClick", !accepted && !close, registry.contains(h.content.contentId))
                if (!accepted) assertEquals(if (close) 1 else 0, h.callbacks.filterIsInstance<ContentCloseEvent>().size)
                assertFalse(h.context.isFinishing)
            } finally { h.close() }
        }
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun modalEmptyStepCloseIconClosesOnce() = rejectedStep(DeliveryMethod.MODAL, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun sheetEmptyStepCloseIconClosesOnce() = rejectedStep(DeliveryMethod.BOTTOM_SHEET, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun fullscreenEmptyStepCloseIconClosesOnce() = rejectedStep(DeliveryMethod.FULL_SCREEN, true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun modalEmptyStepWithoutCloseKeepsWindow() = rejectedStep(DeliveryMethod.MODAL, false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun sheetEmptyStepWithoutCloseKeepsWindow() = rejectedStep(DeliveryMethod.BOTTOM_SHEET, false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun fullscreenEmptyStepWithoutCloseKeepsWindow() = rejectedStep(DeliveryMethod.FULL_SCREEN, false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun modalEmptySubmitStepKeepsAnswers() = rejectedStep(DeliveryMethod.MODAL, true, submit = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun sheetEmptySubmitStepKeepsAnswers() = rejectedStep(DeliveryMethod.BOTTOM_SHEET, true, submit = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun fullscreenEmptySubmitStepKeepsAnswers() = rejectedStep(DeliveryMethod.FULL_SCREEN, true, submit = true)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun modalEmptySubmitWithoutCloseKeepsAnswers() = rejectedStep(DeliveryMethod.MODAL, false, submit = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun sheetEmptySubmitWithoutCloseKeepsAnswers() = rejectedStep(DeliveryMethod.BOTTOM_SHEET, false, submit = true)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) fun fullscreenEmptySubmitWithoutCloseKeepsAnswers() = rejectedStep(DeliveryMethod.FULL_SCREEN, false, submit = true)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun pictureOnlyStepOpens() = acceptedPreparedStep(false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun preparationFillsEmptyStep() = acceptedPreparedStep(true)
    private fun acceptedPreparedStep(fill: Boolean) = runBlocking {
        for (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.FULL_SCREEN)) {
            val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true, closeOnClick = true, targetTransform = { target ->
                target.copy(deliveryMethod = delivery, variables = Variables.fromJson(mapOf("elements" to emptyList<Any>(),
                    "frameUI" to mapOf("container" to mapOf("style" to if (fill) emptyMap<String, Any>() else mapOf("padding" to mapOf("top" to 8, "bottom" to 4), "backgroundImage" to "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=")))))) })
            try {
                if (fill) GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                    InAppPreparation { content, _ -> content.copy(variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "text", "text" to "Filled"))))) })
                h.show(); h.drawModalStep(); h.clickAction(inDialog = true, finishClosing = false)
                h.awaitTrackingJobs(); h.flush()
                val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }.get(h.sdk) as InAppPresentationRegistry
                assertTrue("The prepared destination must be shown", registry.contains("step-two"))
                assertFalse("The source must be replaced", registry.contains(h.content.contentId))
                assertFalse(h.context.isFinishing)
            } finally { h.close() }
        }
    }

    private fun rejectedStep(delivery: DeliveryMethod, close: Boolean, submit: Boolean = false) = runBlocking {
        for (target in listOf("unknown", "empty", "products", "inline", "method", "missing")) {
            // Ordinary close icons in a form must remain ordinary clicks.
            val h = Harness(delivery = delivery, closeOnClick = close, closeIcon = true, formWindow = true)
            try {
                h.show()
                h.drawModalStep()
                h.awaitPath("/impression")
                @Suppress("UNCHECKED_CAST")
                val form = (GravitySDK::class.java.getDeclaredField("formBindings").apply { isAccessible = true }
                    .get(h.sdk) as List<ai.gravityfield.gravity_sdk.forms.FormBinding>).last()
                form.session.edit("answer", "Saved answer")
                GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                    InAppPreparation { content, _ -> when (target) {
                        "unknown" -> content.copy(variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "future")))))
                        "empty" -> content.copy(variables = Variables.fromJson(mapOf("elements" to emptyList<Any>())))
                        "products" -> content.copy(products = null, variables = Variables.fromJson(mapOf("elements" to listOf(mapOf("type" to "productsContainer")))))
                        "inline" -> content.copy(deliveryMethod = DeliveryMethod.INLINE)
                        "method" -> content.copy(deliveryMethod = DeliveryMethod.UNKNOWN)
                        else -> null
                    } })
                if (submit) {
                    val model = OnClickModel.fromJson(mapOf("action" to "submit_form", "closeOnClick" to close,
                        "event" to mapOf("type" to "survey", "name" to "Survey"),
                        "default" to mapOf("do" to listOf(mapOf("effect" to "open_step", "step" to if (target == "missing") 999 else 2)))))
                    h.sdk.onClickHandler(model, h.content, h.campaign, h.context, opening = form.opening)
                } else {
                    h.clickAction(inDialog = true, finishClosing = false, closeIcon = true)
                }
                h.awaitTrackingJobs(); h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
                assertFalse("The host screen must stay in place", h.context.isFinishing || h.context.isDestroyed)
                assertEquals("Answers survive a refused target", "Saved answer", form.session.state["answer"])
                if (close && !submit) {
                    assertFalse("Empty target must close the SDK window", h.isRegistered())
                    assertEquals(1, h.callbacks.filterIsInstance<ContentCloseEvent>().size)
                    assertEquals(1, h.paths.count { it == "/close" })
                } else {
                    assertTrue("Rejected target keeps the source", h.isRegistered())
                    assertFalse(form.session.finished)
                    assertEquals(0, h.callbacks.filterIsInstance<ContentCloseEvent>().size)
                    assertEquals(0, h.paths.count { it == "/close" })
                }
            } finally { h.close() }
        }
    }

    @Test fun unknownSnackbarCloseOnClickClosesOnce() = unknownCloseOnClick(DeliveryMethod.SNACK_BAR)
    @Test fun unknownModalCloseOnClickClosesOnce() = unknownCloseOnClick(DeliveryMethod.MODAL)
    @Test fun unknownSheetCloseOnClickClosesOnce() = unknownCloseOnClick(DeliveryMethod.BOTTOM_SHEET)
    @Test fun unknownFullscreenCloseOnClickClosesOnce() = unknownCloseOnClick(DeliveryMethod.FULL_SCREEN)
    private fun unknownCloseOnClick(delivery: DeliveryMethod) = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, delivery = delivery, buttonAction = "future", closeOnClick = true)
        try {
            h.show()
            if (delivery == DeliveryMethod.MODAL || delivery == DeliveryMethod.BOTTOM_SHEET) h.drawModalStep() else h.drawContent()
            h.awaitPath("/impression")
            val click = h.clickAction(inDialog = delivery == DeliveryMethod.MODAL || delivery == DeliveryMethod.BOTTOM_SHEET, finishClosing = false)
            click() // Retained semantics callback during the closing animation.
            h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
            assertEquals(delivery.toString(), 1, h.paths.count { it == "/close" })
            assertEquals(delivery.toString(), 1, h.callbacks.count { it is ContentCloseEvent })
            assertFalse(h.paths.toString(), "/foreign" in h.paths)
        } finally { h.close() }
    }

    @Test fun snackbarSubmitCloseOnClickIsTappableAndOnlyTracksClose() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, buttonAction = "submit_form", closeOnClick = true)
        try {
            h.show(); h.drawContent(); h.awaitPath("/impression")
            val click = h.clickAction(finishClosing = false)
            click()
            h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertTrue(h.paths.toString(), h.paths.all { it in setOf("/impression", "/visible", "/close") })
        } finally { h.close() }
    }

    @Test fun snackbarSubmitWithoutCloseOnClickDoesNothing() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, buttonAction = "submit_form", closeOnClick = false)
        try {
            h.show(); h.drawContent(); h.awaitPath("/impression")
            h.clickAction(); h.awaitTrackingJobs(); h.flush()
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
            assertFalse(h.paths.toString(), "/submit" in h.paths || "/close" in h.paths)
            assertTrue(h.isOverlayAttached())
        } finally { h.close() }
    }

    @Test fun snackbarIgnoresKnownActionTapDuringClosing() = knownActionDuringClosing(DeliveryMethod.SNACK_BAR)
    @Test fun sheetIgnoresKnownActionTapDuringClosing() = knownActionDuringClosing(DeliveryMethod.BOTTOM_SHEET)
    private fun knownActionDuringClosing(delivery: DeliveryMethod) = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, delivery = delivery, buttonAction = "copy", closeOnClick = true)
        try {
            h.show()
            if (delivery == DeliveryMethod.BOTTOM_SHEET) h.drawModalStep() else h.drawContent()
            h.awaitPath("/impression")
            val click = h.clickAction(inDialog = delivery == DeliveryMethod.BOTTOM_SHEET, finishClosing = false)
            click()
            h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/copy" })
            assertEquals(1, h.callbacks.count { it is CopyEvent })
            assertEquals(1, h.paths.count { it == "/close" })
        } finally { h.close() }
    }

    @Test fun dismissBeforeAppearanceReportsRemovalWithoutImpressionOrClose() = runBlocking {
        val h = Harness()
        try {
            val view = h.show()
            repeat(8) { h.composeWithoutDrawing() }
            val results = mutableListOf<Boolean>()
            h.sdk.dismissInApp(h.content.contentId) {
                assertNull("Completion must follow physical removal", view.parent)
                results += it
            }
            h.flush(); h.awaitTrackingJobs(); h.flush()
            assertEquals(listOf(true), results)
            assertNull(view.parent)
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(0, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(0, h.paths.count { it == "/close" || it == "/impression" })
            h.advanceWithoutDrawing(1500); h.awaitTrackingJobs(); h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertEquals(0, h.paths.count { it == "/visible" })
            assertNotNull(h.reserveAgain())
            h.sdk.dismissInApp(h.content.contentId) { results += it }; h.flush()
            assertEquals(listOf(true, false), results)
        } finally { h.close() }
    }

    @Test fun dismissUnappearedSnackbarWithCountedSharedOpeningReleasesReservation() = runBlocking {
        val h = Harness()
        var count = 0
        val opening = ModalImpressionSession { count++; true }
        opening.contentFrame(true) // An earlier modal step already qualified this opening.
        try {
            val view = h.show(opening)
            repeat(8) { h.composeWithoutDrawing() }
            var removed: Boolean? = null
            h.sdk.dismissInApp(h.content.contentId) { removed = it }; h.flush()
            assertEquals(true, removed)
            assertNull(view.parent)
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent || it is ContentImpressionEvent })
            assertEquals(1, count)
            assertNotNull("Silent removal still releases the UI reservation", h.reserveAgain())
        } finally { h.close() }
    }

    @Test fun dismissAfterAppearanceReportsRemovalAndExactlyOneClose() = runBlocking {
        val h = Harness()
        try {
            val view = h.show(); h.drawContent(); h.awaitPath("/impression")
            val results = mutableListOf<Boolean>()
            h.sdk.dismissInApp(h.content.contentId) {
                assertNull("Completion must follow physical removal", view.parent)
                results += it
            }
            h.flush(); h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(listOf(true), results)
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.paths.count { it == "/impression" })
            h.sdk.dismissInApp(h.content.contentId) { results += it }; h.flush()
            assertEquals(listOf(true, false), results)
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }

    @Test fun crossReviewFocusLossBetweenFramesRestartsVisibilityClock() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.advanceWithoutDrawing(600)
            h.focus(false)
            // Focus can be lost and regained between two composition frames.
            h.focus(true)
            h.advanceWithoutDrawing(600)
            h.awaitTrackingJobs(); h.flush()
            assertEquals("Refocus needs its own uninterrupted 1 second", 0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            repeat(8) { h.composeWithoutDrawing() }
            h.advanceWithoutDrawing(1100); h.awaitPath("/visible"); h.awaitVisibleCallback(); h.awaitTrackingJobs()
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.focus(false); h.focus(true)
            repeat(8) { h.composeWithoutDrawing() }
            h.advanceWithoutDrawing(1100); h.awaitTrackingJobs()
            assertEquals("Refocus cannot count a completed opening twice", 1, h.callbacks.count { it is ContentVisibleImpressionEvent })
        } finally { h.close() }
    }

    @Test fun presentationLockAfterDrawKeepsPendingWrimp() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.sdk.lockPresentation(); h.advanceWithoutDrawing(1500)
            h.awaitTrackingJobs(); h.awaitPath("/visible"); h.flush()
            assertEquals(1, h.paths.count { it == "/impression" })
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.awaitPath("/visible")
        } finally { h.close() }
    }
    @Test fun newScreenAfterDrawKeepsPendingWrimp() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.trackNewScreen(); h.advanceWithoutDrawing(1500)
            h.awaitPath("/visible"); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.awaitPath("/visible")
        } finally { h.close() }
    }
    @Test fun newScreenBeforeDrawStillImpressesBeforeAutomaticClose() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.trackNewScreen(); h.drawContent()
            h.advanceWithoutDrawing(1500)
            h.awaitPath("/impression"); h.awaitPath("/visible"); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.advanceWithoutDrawing(3500); h.finishAnimations(); h.awaitTrackingJobs()
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            h.awaitPath("/impression"); h.awaitPath("/visible")
        } finally { h.close() }
    }
    @Test fun focusAfterLastDrawCountsWithoutAnotherDraw() = runBlocking {
        val h = Harness()
        try {
            h.focus(false); h.show(); h.drawContent()
            assertEquals(0, h.callbacks.count { it is ContentImpressionEvent })
            h.focus(true); repeat(8) { h.composeWithoutDrawing() }
            h.advanceWithoutDrawing(1500)
            h.awaitPath("/impression"); h.awaitPath("/visible"); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.awaitPath("/impression"); h.awaitPath("/visible")
        } finally { h.close() }
    }
    @Test fun templateOneDoesNotImpressBeforeItsFirstDraw() = runBlocking { noPreDrawImpression(TemplateSystemName.SNACKBAR_1) }
    @Test fun templateTwoDoesNotImpressBeforeItsFirstDraw() = runBlocking { noPreDrawImpression(TemplateSystemName.SNACKBAR_2) }
    private suspend fun noPreDrawImpression(template: TemplateSystemName) {
        val h = Harness(template)
        try {
            val view = h.show()
            repeat(8) { h.composeWithoutDrawing() }
            h.sdk.dismissInApp(h.content.contentId); h.flush(); h.awaitTrackingJobs(); h.flush()
            assertEquals(0, h.paths.count { it == "/close" })
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
            assertNull(view.parent)
            assertEquals("Composition alone must not count as appearance", 0, h.paths.count { it == "/impression" })
            h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun actualDrawImpressesOnceAcrossRedrawAndForegroundChanges() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.awaitPath("/impression")
            h.drawContent(); h.flush()
            assertEquals(1, h.paths.count { it == "/impression" })
            h.pauseAndResume(); h.drawContent(); h.flush()
            assertEquals(1, h.paths.count { it == "/impression" })
        } finally { h.close() }
    }
    @Test fun qualifiedVisibilityStagesDurableWrimpBeforeTheRealGetCompletes() = runBlocking {
        val h = Harness()
        try {
            h.blockVisible = true
            h.show(); h.drawContent()
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.advanceWithoutDrawing(900)
            assertEquals("Visibility must last a full second", 0, h.paths.count { it == "/visible" })
            h.advanceWithoutDrawing(200)
            h.awaitPath("/visible"); h.flush()
            assertTrue("A real pending GET must have a durable entry", h.store.all().any { it.contentId == h.content.contentId })
            assertEquals(1, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.drawContent(); h.advanceWithoutDrawing(1100)
            assertEquals(1, h.paths.count { it == "/visible" })
            h.sdk.dismissInApp(h.content.contentId); h.flush()
            assertNull("Visible durable reservation remains protected until ACK", h.reserveAgain())
            h.release.countDown()
            withTimeout(30_000) { while (h.store.all().isNotEmpty()) { h.flush(); delay(5) } }
            assertNotNull("ACK releases durable protection", h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun snackbarUsesTheSuppliedOpeningAndCannotCountItTwice() = runBlocking {
        val h = Harness()
        var count = 0
        val opening = ModalImpressionSession { count++; true }
        try {
            h.show(opening); h.drawContent(); h.advanceWithoutDrawing(1100)
            assertEquals("showBackendContent's opening must reach the snackbar detector", 1, count)
            opening.contentFrame(true); opening.contentFrame(true); opening.explicitClose()
            assertEquals("Later modal-step confirmations share this opening", 1, count)
        } finally { h.close() }
    }
    @Test fun closingBeforeTheVisibilityIntervalDoesNotSendWrimp() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.sdk.dismissInApp(h.content.contentId); h.flush()
            h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertTrue(h.store.all().isEmpty()); assertTrue(h.store.staged().isEmpty())
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun backDuringVisibilityWaitDoesNotQualifyDuringExit() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.advanceWithoutDrawing(900)
            h.context.onBackPressedDispatcher.onBackPressed()
            h.advanceWithoutDrawing(200)
            h.awaitTrackingJobs(); h.flush()
            assertEquals("The exit animation must not extend the visibility interval", 0,
                h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.finishAnimations(); h.awaitPath("/close")
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }
    @Test fun changingUserDuringVisibilityWaitCannotSendOldWrimp() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.sdk.setUser("different-user", "different-session")
            h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertTrue(h.store.all().isEmpty()); assertTrue(h.store.staged().isEmpty())
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun backgroundBeforeQualificationClosesWithoutWrimpAndReleasesReservation() = runBlocking {
        val h = Harness()
        try {
            val view = h.show(); h.drawContent(); h.background(); h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertNull(view.parent)
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun dismissInAppBeforeTimerSendsOneCloseAndNoLaterClose() = runBlocking {
        val h = Harness()
        try {
            val view = h.show(durationSeconds = 10); h.drawContent(); h.awaitPath("/impression")
            h.advanceWithoutDrawing(5000); h.awaitTrackingJobs(); h.flush()
            assertNotNull("Configured duration must outlast Material's four-second default", view.parent)
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })

            val results = mutableListOf<Boolean>()
            h.sdk.dismissInApp(h.content.contentId) {
                assertNull("Completion must follow physical removal", view.parent)
                results += it
            }
            h.flush(); h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(listOf(true), results)
            assertFalse(h.isRegistered())
            h.advanceWithoutDrawing(11_000); h.awaitTrackingJobs(); h.flush()
            assertNull(view.parent)
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            h.sdk.dismissInApp(h.content.contentId) { results += it }; h.flush()
            assertEquals(listOf(true, false), results)
        } finally { h.close() }
    }

    @Test fun zeroDurationFallsBackThenClosesWithoutImpressionWhenNeverDrawn() = runBlocking {
        val h = Harness()
        try {
            val view = h.show(durationSeconds = 0)
            repeat(8) { h.composeWithoutDrawing() }
            h.advanceWithoutDrawing(3500)
            assertNotNull("Invalid zero duration must use the four-second fallback", view.parent)
            h.advanceWithoutDrawing(500)
            h.finishAnimations()
            h.awaitTrackingJobs(); h.flush()
            assertNull("The fallback timeout must remove the overlay without waiting for a draw", view.parent)
            assertFalse(h.isRegistered())
            assertEquals(0, h.callbacks.count { it is ContentImpressionEvent || it is ContentVisibleImpressionEvent || it is ContentCloseEvent })
            assertEquals(0, h.paths.count { it == "/impression" || it == "/visible" || it == "/close" })
            assertNotNull("An undrawn timeout must release its campaign reservation", h.reserveAgain())

            val next = h.content.copy(contentId = "next-snackbar")
            val campaign = Campaign(null, listOf(CampaignVariation("next-campaign", "e", "v", "d", listOf(next))))
            val request = h.sdk.presentationGate.beginRequest("/next", false)
            val reservation = h.sdk.presentationGate.reserve("next-campaign", request)
            assertNotNull("Another campaign may reserve after the timeout", reservation)
            assertTrue(h.sdk.presentationGate.present(requireNotNull(reservation), listOf(next.contentId)) {
                h.tryShowDirect(content = next, campaign = campaign)
            })
            h.sdk.dismissInApp(next.contentId); h.flush()
        } finally { h.close() }
    }

    @Test fun closeButtonBeforeTimerSendsOneCloseAndNoLaterClose() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2)
        try {
            val view = h.show(durationSeconds = 10); h.drawContent(); h.awaitPath("/impression")
            h.clickAction(); h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertNull(view.parent)
            assertFalse(h.isRegistered())
            h.advanceWithoutDrawing(11_000); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
        } finally { h.close() }
    }

    @Test fun backgroundBeforeTimerSendsOneCloseAndNoLaterClose() = runBlocking {
        val h = Harness()
        try {
            val view = h.show(durationSeconds = 10); h.drawContent(); h.awaitPath("/impression")
            h.background(); h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertNull(view.parent)
            assertFalse(h.isRegistered())
            h.advanceWithoutDrawing(11_000); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
        } finally { h.close() }
    }

    @Test fun configurationRecreationKeepsRemainingSnackbarDuration() = runBlocking {
        val h = Harness()
        try {
            val oldView = h.show(durationSeconds = 10); h.drawContent(); h.awaitPath("/impression")
            h.advanceWithoutDrawing(6000); h.awaitTrackingJobs()
            assertNotNull(oldView.parent)
            h.recreate(); h.drawContent()
            val restored = h.currentOverlay()
            assertNotSame(oldView, restored)
            assertFalse(oldView.isAttachedToWindow)
            h.advanceWithoutDrawing(3900); h.awaitTrackingJobs(); h.flush()
            assertNotNull("Rotation must preserve the remaining time", restored.parent)
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
            h.advanceWithoutDrawing(200); h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
            assertNull("Rotation must not restart the ten-second duration", restored.parent)
            h.awaitPath("/close")
            assertFalse(h.isRegistered())
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            h.advanceWithoutDrawing(11_000); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
        } finally { h.close() }
    }

    @Test fun closeActionAndOnCloseSendOneUrlAndOneHostCallback() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2)
        try {
            h.show(); h.drawContent(); h.clickAction()
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun fullscreenCloseActionAndOnCloseSendOneUrlAndOneHostCallback() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.FULL_SCREEN)
        try {
            h.show(); h.drawContent(); h.clickAction()
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }
    @Test fun modalCloseActionAndOnCloseSendOneUrlAndOneHostCallback() = sharedModalClose(DeliveryMethod.MODAL)
    @Test fun sheetCloseActionAndOnCloseSendOneUrlAndOneHostCallback() = sharedModalClose(DeliveryMethod.BOTTOM_SHEET)
    private fun sharedModalClose(delivery: DeliveryMethod) = runBlocking {
        val h = Harness(delivery = delivery)
        try {
            h.show(); h.drawModalStep(); h.clickAction(inDialog = true)
            repeat(60) { h.composeWithoutDrawing() }
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }
    @Test fun sheetCloseStillReportsOnceWhenHostIsDestroyedDuringHide() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.BOTTOM_SHEET)
        try {
            h.show(); h.drawModalStep()
            h.clickAction(inDialog = true)
            // hide() has started but cannot complete until more animation frames.
            assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
            h.destroyActivity()
            repeat(60) { h.composeWithoutDrawing() }
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }

    @Test fun repeatedSheetCloseTapDuringHideDoesNotSendTwice() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.BOTTOM_SHEET)
        try {
            h.show(); h.drawModalStep()
            val click = h.clickAction(inDialog = true)
            assertTrue(click.invoke()); h.flush()
            repeat(60) { h.composeWithoutDrawing() }
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertTrue(click.invoke()); h.flush(); h.awaitTrackingJobs()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }

    @Test fun fullscreenCloseWithoutVisibleImpressionUrlStillReportsOnce() = closeWithoutVisibleUrl(DeliveryMethod.FULL_SCREEN)
    @Test fun modalCloseWithoutVisibleImpressionUrlStillReportsOnce() = closeWithoutVisibleUrl(DeliveryMethod.MODAL)
    @Test fun sheetCloseWithoutVisibleImpressionUrlStillReportsOnce() = closeWithoutVisibleUrl(DeliveryMethod.BOTTOM_SHEET)
    private fun closeWithoutVisibleUrl(delivery: DeliveryMethod) = runBlocking {
        val h = Harness(delivery = delivery, hasVisibleUrl = false)
        try {
            h.show()
            if (delivery == DeliveryMethod.FULL_SCREEN) h.drawContent() else h.drawModalStep()
            h.clickAction(inDialog = delivery != DeliveryMethod.FULL_SCREEN)
            repeat(60) { h.composeWithoutDrawing() }
            h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }

    @Test fun modalDismissalBeforeFirstDrawRemainsSilentWithOrWithoutVisibleUrl() = runBlocking {
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) {
            for (hasVisibleUrl in listOf(true, false)) {
                val h = Harness(delivery = delivery, hasVisibleUrl = hasVisibleUrl)
                try {
                    h.show()
                    h.sdk.dismissInApp(h.content.contentId); h.flush()
                    repeat(60) { h.composeWithoutDrawing() }
                    h.awaitTrackingJobs(); h.flush()
                    assertEquals(0, h.paths.count { it == "/close" })
                    assertEquals(0, h.callbacks.count { it is ContentCloseEvent })
                } finally { h.close() }
            }
        }
    }

    @Test fun externallyDismissedNativeDialogReportsClose() = runBlocking {
        for (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) {
            for (hasVisibleUrl in listOf(true, false)) {
                val h = Harness(delivery = delivery, hasVisibleUrl = hasVisibleUrl)
                try {
                    h.show(); h.drawModalStep(); h.hostRemove(HostRemoval.DIALOG)
                    repeat(60) { h.composeWithoutDrawing() }; h.awaitTrackingJobs(); h.flush()
                    assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
                    assertEquals(1, h.paths.count { it == "/close" })
                } finally { h.close() }
            }
        }
    }

    @Test fun externallyRemovedOverlayWithoutWrimpReportsClose() = runBlocking {
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.SNACK_BAR)) {
            val h = Harness(delivery = delivery, hasVisibleUrl = false)
            try {
                h.show()
                if (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) h.drawModalStep() else h.drawContent()
                h.hostRemove(HostRemoval.OVERLAY)
                repeat(60) { h.composeWithoutDrawing() }; h.awaitTrackingJobs(); h.flush()
                assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
                assertEquals(1, h.paths.count { it == "/close" })
            } finally { h.close() }
        }
    }

    private enum class HostRemoval { OVERLAY, FINISH, DESTROY, RECREATE, DIALOG }

    @Test fun hostRemovalReportsExactlyOnceOnlyAfterAppearance() = runBlocking {
        val failures = mutableListOf<String>()
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.SNACK_BAR)) {
            for (removal in HostRemoval.entries) {
                if (removal == HostRemoval.DIALOG && delivery !in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) continue
                for (appeared in listOf(false, true)) {
                    val h = Harness(delivery = delivery)
                    try {
                        h.show()
                        if (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) {
                            if (appeared) h.drawModalStep() else repeat(8) { h.composeWithoutDrawing() }
                        } else if (appeared) h.drawContent()
                        val dialog = if (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) org.robolectric.shadows.ShadowDialog.getLatestDialog() else null
                        h.hostRemove(removal)
                        repeat(60) { h.composeWithoutDrawing() }
                        h.awaitTrackingJobs(); h.flush()
                        println("HOST_MATRIX $delivery $removal appeared=$appeared close=${h.callbacks.count { it is ContentCloseEvent }} url=${h.paths.count { it == "/close" }} overlay=${h.isOverlayAttached()} dialog=${dialog?.isShowing} dialogAttached=${dialog?.window?.decorView?.isAttachedToWindow} changing=${h.changingConfigurations()} gateFree=${h.reserveAgain() != null}")
                        if (removal != HostRemoval.RECREATE) {
                            val expected = if (appeared) 1 else 0
                            if (h.callbacks.count { it is ContentCloseEvent } != expected || h.paths.count { it == "/close" } != expected) failures += "$delivery/$removal appeared=$appeared"
                            if (h.isOverlayAttached()) failures += "$delivery/$removal left an overlay"
                            var removedAgain: Boolean? = null
                            h.sdk.dismissInApp(h.content.contentId) { removedAgain = it }; h.flush()
                            assertEquals("External removal must retire the registry entry", false, removedAgain)
                            assertFalse("External removal must release the presentation guard", h.isRegistered())
                        }
                    } finally { h.close() }
                }
            }
        }
        assertEquals("Close mismatch cases", emptyList<String>(), failures)
    }

    @Test fun destroyedHostCannotKeepTheShowingGuardLocked() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.MODAL, hasVisibleUrl = false)
        try {
            h.show(); h.drawModalStep()
            h.hostRemove(HostRemoval.DESTROY)
            repeat(8) { h.composeWithoutDrawing() }
            assertFalse("A destroyed host has no showing window", h.isRegistered())
        } finally { h.close() }
    }

    @Test fun configurationRecreationKeepsTheSameShowing() = runBlocking {
        val failures = mutableListOf<String>()
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.SNACK_BAR)) {
            for (appearedBefore in listOf(true, false)) {
                val h = Harness(delivery = delivery)
                val case = "$delivery appearedBefore=$appearedBefore"
                val native = delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)
                try {
                    val oldOverlay = h.show()
                    val opening = h.openingFor(oldOverlay)
                    if (appearedBefore) {
                        if (native) h.drawModalStep() else h.drawContent()
                        h.advanceWithoutDrawing(1100); h.awaitTrackingJobs()
                    } else repeat(8) { h.composeWithoutDrawing() }
                    val oldActivity = h.context
                    val oldDialog = if (native) org.robolectric.shadows.ShadowDialog.getLatestDialog() else null

                    h.recreate()
                    assertTrue("$case must be a configuration change", oldActivity.isChangingConfigurations)
                    assertNotSame(oldActivity, h.context)
                    if (native) h.drawModalStep() else h.drawContent()
                    h.advanceWithoutDrawing(1100)
                    repeat(20) { h.composeWithoutDrawing() }
                    h.awaitTrackingJobs(); h.flush()

                    val restored = h.currentOverlay()
                    if (restored === oldOverlay || !restored.isAttachedToWindow) failures += "$case not restored in the new Activity"
                    if (h.openingFor(restored) !== opening) failures += "$case restored with another opening"
                    if (native && org.robolectric.shadows.ShadowDialog.getLatestDialog().let { it === oldDialog || !it.isShowing }) failures += "$case native window not restored"
                    if (h.callbacks.count { it is ContentCloseEvent } != 0 || h.paths.count { it == "/close" } != 0) failures += "$case closed on rotation"
                    if (h.callbacks.count { it is ContentImpressionEvent } != 1 || h.paths.count { it == "/impression" } != 1) failures += "$case impression=${h.paths.count { it == "/impression" }}"
                    if (h.paths.count { it == "/visible" } > 1) failures += "$case visible=${h.paths.count { it == "/visible" }}"
                    if (opening?.hasAppeared != true) failures += "$case did not appear in the new Activity"
                    if (!h.isRegistered()) failures += "$case registry released on rotation"
                    if (h.tryShowDirect()) failures += "$case same content stacked after rotation"
                    if (h.tryShowDirect(content = h.content.copy(contentId = "replacement"))) failures += "$case same campaign stacked after rotation"

                    var dismissed: Boolean? = null
                    h.sdk.dismissInApp(h.content.contentId) { dismissed = it }
                    repeat(20) { h.composeWithoutDrawing() }
                    h.awaitTrackingJobs(); h.flush()
                    if (dismissed != true) failures += "$case dismiss after rotation=$dismissed"
                    if (h.callbacks.count { it is ContentCloseEvent } != 1 || h.paths.count { it == "/close" } != 1) failures += "$case close after rotation=${h.paths.count { it == "/close" }}"
                    // Native modals confirm WRIMP at the latest on explicit close; still exactly one.
                    if (h.paths.count { it == "/visible" } != 1) failures += "$case visible after close=${h.paths.count { it == "/visible" }}"
                    if (restored.isAttachedToWindow) failures += "$case restored overlay left attached"
                    if (h.isRegistered()) failures += "$case registry kept after close"
                    var again: Boolean? = null
                    h.sdk.dismissInApp(h.content.contentId) { again = it }; h.flush()
                    if (again != false) failures += "$case released twice"
                } finally { h.close() }
            }
        }
        assertEquals("Rotation mismatch cases", emptyList<String>(), failures)
    }

    @Test fun repeatedRecreationThenRealDestroyClosesOnce() = runBlocking {
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.SNACK_BAR)) {
            val h = Harness(delivery = delivery)
            val native = delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)
            try {
                h.show()
                if (native) h.drawModalStep() else h.drawContent()
                repeat(2) {
                    h.recreate()
                    if (native) h.drawModalStep() else h.drawContent()
                }
                h.awaitTrackingJobs()
                assertEquals("$delivery no close on rotation", 0, h.callbacks.count { it is ContentCloseEvent })
                assertEquals("$delivery one impression", 1, h.paths.count { it == "/impression" })
                h.destroyActivity()
                repeat(20) { h.composeWithoutDrawing() }
                h.awaitTrackingJobs(); h.flush()
                assertEquals("$delivery real destroy closes once", 1, h.callbacks.count { it is ContentCloseEvent })
                assertEquals("$delivery real destroy close URL once", 1, h.paths.count { it == "/close" })
                assertFalse("$delivery registry released", h.isRegistered())
            } finally { h.close() }
        }
    }

    @Test fun attachedContentCannotStackAfterGateExpiryOrDirectShow() = runBlocking {
        for (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET,
            DeliveryMethod.FULL_SCREEN, DeliveryMethod.SNACK_BAR)) {
            for (background in listOf(false, true)) {
                if (background && delivery == DeliveryMethod.SNACK_BAR) continue // closes on STOP
                val h = Harness(delivery = delivery, hasVisibleUrl = false)
                try {
                    h.expireGateImmediately()
                    h.show()
                    if (delivery in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) h.drawModalStep()
                    else h.drawContent()
                    h.awaitTrackingJobs()
                    if (background) { h.background(); h.resume() }
                    assertFalse("$delivery background=$background automatic duplicate", h.tryShow())
                    assertFalse("$delivery direct duplicate", h.tryShowDirect())
                    assertFalse("$delivery same campaign with another content ID", h.tryShowDirect(content = h.content.copy(contentId = "replacement")))
                    h.sdk.presentationGate.acknowledgedCampaign(h.campaign.payload.first().campaignId)
                    assertFalse("$delivery acknowledged but still attached", h.tryShow())
                    h.awaitTrackingJobs()
                    assertEquals(1, h.paths.count { it == "/impression" })
                    h.sdk.dismissInApp(h.content.contentId); h.flush()
                    repeat(40) { h.composeWithoutDrawing() }
                    assertTrue("$delivery must reopen after close", h.tryShow())
                } finally { h.close() }
            }
        }
    }

    @Test fun differentCampaignIsSkippedWhileAnInAppIsOpen() = runBlocking {
        val covering = listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.FULL_SCREEN)
        for (open in covering) {
            for (next in covering + DeliveryMethod.SNACK_BAR) {
                val h = Harness(delivery = open, hasVisibleUrl = false)
                try {
                    h.show()
                    if (open in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) h.drawModalStep()
                    else h.drawContent()
                    h.awaitTrackingJobs()
                    val other = h.content.copy(contentId = "other-content", deliveryMethod = next,
                        templateSystemName = if (next == DeliveryMethod.SNACK_BAR) TemplateSystemName.SNACKBAR_1 else null)
                    val otherCampaign = Campaign(null, listOf(CampaignVariation("other-campaign", "e", "v", "d", listOf(other))))
                    assertFalse("$next must not open above $open", h.tryShowDirect(content = other, campaign = otherCampaign))
                    h.sdk.dismissInApp(h.content.contentId); h.flush()
                    repeat(40) { h.composeWithoutDrawing() }
                    assertFalse("$open registry released", h.isRegistered())
                    assertTrue("$next opens after $open closed", h.tryShowDirect(content = other, campaign = otherCampaign))
                    h.sdk.dismissInApp(other.contentId); h.flush()
                    repeat(40) { h.composeWithoutDrawing() }
                } finally { h.close() }
            }
        }
    }

    @Test fun visibleSnackbarSkipsAnotherSnackbarButNotAModal() = runBlocking {
        for (next in listOf(DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET, DeliveryMethod.FULL_SCREEN)) {
            val h = Harness(hasVisibleUrl = false)
            try {
                h.show()
                h.drawContent()
                h.awaitTrackingJobs()
                fun other(id: String, delivery: DeliveryMethod) = h.content.copy(contentId = id, deliveryMethod = delivery,
                    templateSystemName = if (delivery == DeliveryMethod.SNACK_BAR) TemplateSystemName.SNACKBAR_1 else null)
                fun campaign(id: String, content: CampaignContent) =
                    Campaign(null, listOf(CampaignVariation(id, "e", "v", "d", listOf(content))))
                val snackbar = other("other-snackbar", DeliveryMethod.SNACK_BAR)
                assertFalse("snackbar must not open above a snackbar",
                    h.tryShowDirect(content = snackbar, campaign = campaign("other-snackbar-campaign", snackbar)))
                val modal = other("other-modal", next)
                assertTrue("$next opens while a snackbar is visible",
                    h.tryShowDirect(content = modal, campaign = campaign("other-modal-campaign", modal)))
                h.sdk.dismissInApp(modal.contentId); h.flush()
                repeat(40) { h.composeWithoutDrawing() }
            } finally { h.close() }
        }
    }

    @Test fun appearedModalsWithoutVisibleUrlSurviveBackground() = runBlocking {
        val results = mutableMapOf<DeliveryMethod, Boolean>()
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) {
            val h = Harness(delivery = delivery, hasVisibleUrl = false)
            try {
                h.show()
                if (delivery == DeliveryMethod.FULL_SCREEN) h.drawContent() else h.drawModalStep()
                h.background(); repeat(60) { h.composeWithoutDrawing() }; h.awaitTrackingJobs(); h.flush()
                println("BACKGROUND_MATRIX $delivery overlay=${h.isOverlayAttached()} close=${h.callbacks.count { it is ContentCloseEvent }} url=${h.paths.count { it == "/close" }}")
                results[delivery] = h.isOverlayAttached() && h.callbacks.none { it is ContentCloseEvent } && h.paths.none { it == "/close" }
            } finally { h.close() }
        }
        assertTrue("Appeared modals must remain available on resume without WRIMP: $results", results.values.all { it })
    }

    @Test fun autoWithoutOnCloseSendsOnlyTheCallbackAndReleasesReservation() = runBlocking {
        val h = Harness(hasOnClose = false)
        try {
            val view = h.show(); h.drawContent(); h.awaitPath("/impression"); h.advanceWithoutDrawing(5000); h.finishAnimations()
            h.awaitPath("/visible")
            withTimeout(30_000) {
                while (h.store.all().isNotEmpty() || h.store.staged().isNotEmpty()) { h.flush(); delay(5) }
            }
            h.flush()
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertNull(view.parent)
            assertEquals(0, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun backWithoutOnCloseSendsOnlyTheCallbackAndReleasesReservation() = runBlocking {
        val h = Harness(hasOnClose = false)
        try {
            val view = h.show(); h.drawContent(); h.awaitPath("/impression"); h.pressBack(); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertNull(view.parent)
            assertEquals(0, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun closeButtonWithoutOnCloseSendsItsOwnUrlOnce() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, hasOnClose = false)
        try {
            h.show(); h.drawContent(); h.clickAction(); h.awaitPath("/close"); h.flush()
            assertEquals(1, h.paths.count { it == "/close" })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun destroyedActivityShowFailureReleasesReservation() = runBlocking {
        val h = Harness()
        try { h.destroyActivity(); assertFalse(h.tryShow()); assertNotNull(h.reserveAgain()) } finally { h.close() }
    }
    @Test fun focusLossCannotConsumeVisibilityAndRefocusStartsANewInterval() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.focus(false); h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            h.focus(true); h.drawContent(); h.advanceWithoutDrawing(1100); h.awaitPath("/visible")
            assertEquals(1, h.paths.count { it == "/visible" })
        } finally { h.close() }
    }
    @Test fun unknownTemplateShowFailureReleasesReservation() = runBlocking {
        val h = Harness(TemplateSystemName.UNKNOWN)
        try { assertFalse(h.tryShow()); assertNotNull(h.reserveAgain()) } finally { h.close() }
    }
    @Test fun unknownSnackbarHooksAndButtonsCannotSendForeignUrls() = runBlocking {
        val h = Harness(unknownActions = true)
        try {
            h.show(); h.drawContent()
            h.sdk.onClickHandler(OnClickModel.fromJson(mapOf("action" to "future", "closeOnClick" to false)), h.content, h.campaign, h.context)
            h.sdk.dismissInApp(h.content.contentId); h.flush(); h.awaitTrackingJobs()
            assertFalse(h.paths.toString(), "/foreign" in h.paths)
        } finally { h.close() }
    }

    @Test fun resetDuringVisibilityWaitCannotSendOldWrimp() = runBlocking { identityChange { it.resetUser() } }
    @Test fun restoreDuringVisibilityWaitCannotSendOldWrimp() = runBlocking { identityChange { it.restoreUserId("replacement") } }
    private suspend fun identityChange(change: suspend (GravitySDK) -> Unit) {
        val h = Harness()
        try {
            h.show(); h.drawContent(); change(h.sdk); h.advanceWithoutDrawing(1500)
            assertEquals(0, h.paths.count { it == "/visible" })
            h.flush()
            assertEquals(0, h.callbacks.count { it is ContentVisibleImpressionEvent })
            assertTrue(h.store.all().isEmpty()); assertTrue(h.store.staged().isEmpty())
            assertNotNull(h.reserveAgain())
        } finally { h.close() }
    }
    @Test fun missingFrameUiShowFailureReleasesReservation() = runBlocking {
        val h = Harness(frameUi = false)
        try { assertFalse(h.tryShow()); assertNotNull(h.reserveAgain()) } finally { h.close() }
    }
    @Test fun refusedPreparationClosesSourceEvenWhenPresentationBecomesLocked() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true, closeOnClick = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                InAppPreparation(20_000) { _, _ -> entered.complete(Unit); release.await(); null })
            h.show(); h.drawModalStep()
            h.clickAction(inDialog = true, finishClosing = false)
            withTimeout(5000) { while (!entered.isCompleted) { h.flush(); delay(5) } }
            h.sdk.lockPresentation()
            release.complete(Unit); h.awaitTrackingJobs(); h.flush(); h.finishAnimations()
            assertFalse("A presentation lock must not prevent closing the source", h.isRegistered())
        } finally { release.complete(Unit); h.sdk.unlockPresentation(); h.close() }
    }

    @Test fun lateModalStepCannotCoverAnotherWindow() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                InAppPreparation(20_000) { content, _ -> entered.complete(Unit); release.await(); content })
            h.show(); h.drawModalStep()
            h.clickAction(inDialog = true, finishClosing = false)
            withTimeout(5_000) { while (!entered.isCompleted) { h.flush(); delay(5) } }
            h.sdk.dismissInApp(h.content.contentId); h.flush(); h.finishAnimations()
            val other = h.content.copy(contentId = "other-window")
            val campaign = Campaign(null, listOf(CampaignVariation("other", "e", "v", "d", listOf(other))))
            assertTrue(h.tryShowDirect(content = other, campaign = campaign))
            release.complete(Unit); h.awaitTrackingJobs(); h.flush()
            val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }
                .get(h.sdk) as InAppPresentationRegistry
            assertTrue(registry.contains("other-window"))
            assertFalse("A late step must not cover another opening", registry.contains("step-two"))
        } finally { release.complete(Unit); h.close() }
    }

    @Test fun secondTapCancelsPreviousModalStepPreparation() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val canceled = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        try {
            GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                InAppPreparation(20_000) { content, _ ->
                    if (calls.incrementAndGet() == 1) {
                        entered.complete(Unit)
                        try { release.await() } catch (e: CancellationException) { canceled.complete(Unit); throw e }
                        content.copy(contentId = "stale-step")
                    } else content.copy(contentId = "latest-step")
                })
            h.show(); h.drawModalStep()
            val click = h.clickAction(inDialog = true, finishClosing = false)
            withTimeout(5_000) { while (!entered.isCompleted) { h.flush(); delay(5) } }
            click.invoke(); h.flush()
            withTimeout(5_000) { while (calls.get() < 2) { h.flush(); delay(5) } }
            repeat(10) { h.flush(); delay(5) }
            assertTrue("The previous suspended preparation must be canceled", canceled.isCompleted)
            release.complete(Unit); h.awaitTrackingJobs(); h.flush()
            val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }
                .get(h.sdk) as InAppPresentationRegistry
            assertTrue(registry.contains("latest-step"))
            assertFalse(registry.contains("stale-step"))
        } finally { release.complete(Unit); h.close() }
    }

    @Test fun unknownOnlyPreparedStepWithoutCloseOnClickKeepsCurrentWindow() = runBlocking {
        val h = Harness(delivery = DeliveryMethod.MODAL, openStep = true, closeOnClick = false)
        try {
            GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk,
                InAppPreparation { content, _ -> content.copy(variables = Variables.fromJson(mapOf(
                    "elements" to listOf(mapOf("type" to "future"))))) })
            h.show(); h.drawModalStep(); h.awaitPath("/impression")
            h.clickAction(inDialog = true, finishClosing = false)
            h.awaitTrackingJobs(); h.flush()
            val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }
                .get(h.sdk) as InAppPresentationRegistry
            assertTrue("Keep working source step", registry.contains(h.content.contentId))
            assertFalse("Do not mount unrenderable step", registry.contains("step-two"))
            assertTrue(h.callbacks.filterIsInstance<ContentImpressionEvent>().none { it.content.contentId == "step-two" })
        } finally { h.close() }
    }

    @Test fun modalStepPreparationCanChangeDeliveryMethod() = preparedStep(DeliveryMethod.MODAL, changeDelivery = true)
    @Test fun snackbarStepPreparationCanChangeDeliveryMethod() = preparedStep(DeliveryMethod.SNACK_BAR, changeDelivery = true)
    @Test fun modalStepPreparationSurvivesSourceDismissal() = preparedStep(DeliveryMethod.MODAL, changeDelivery = false)
    @Test fun snackbarStepPreparationSurvivesSourceDismissal() = preparedStep(DeliveryMethod.SNACK_BAR, changeDelivery = false)
    private fun preparedStep(delivery: DeliveryMethod, changeDelivery: Boolean) = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, delivery = delivery, openStep = true, closeOnClick = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val preparation = InAppPreparation(20_000) { content, _ ->
                entered.complete(Unit)
                release.await()
                if (changeDelivery) content.copy(deliveryMethod = DeliveryMethod.FULL_SCREEN) else content
            }
            GravitySDK::class.java.getDeclaredField("inAppPreparation").apply { isAccessible = true }.set(h.sdk, preparation)
            h.show()
            if (delivery == DeliveryMethod.MODAL) h.drawModalStep() else h.drawContent()
            h.awaitPath("/impression")
            h.clickAction(inDialog = delivery == DeliveryMethod.MODAL, finishClosing = false)
            withTimeout(10_000) { while (!entered.isCompleted) { h.flush(); delay(5) } }
            if (!changeDelivery) {
                var dismissed: Boolean? = null
                h.sdk.dismissInApp(h.content.contentId) { dismissed = it }
                h.flush(); h.finishAnimations()
                assertEquals("Source closes while preparation is suspended", true, dismissed)
            }
            release.complete(Unit)
            h.awaitTrackingJobs(); h.flush()
            val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations").apply { isAccessible = true }
                .get(h.sdk) as InAppPresentationRegistry
            assertTrue("An accepted step must still be presented", registry.contains("step-two"))
            if (changeDelivery) h.drawCurrentContent() else h.drawModalStep()
            h.awaitTrackingJobs(); h.flush()
            val next = h.callbacks.filterIsInstance<ContentImpressionEvent>().single { it.content.contentId == "step-two" }
            assertEquals(if (changeDelivery) DeliveryMethod.FULL_SCREEN else DeliveryMethod.MODAL, next.content.deliveryMethod)
            h.sdk.dismissInApp("step-two")
            h.finishAnimations(); h.awaitTrackingJobs(); h.flush()
            // Preserve the base's separate close for an explicitly dismissed modal source.
            assertEquals(if (!changeDelivery && delivery == DeliveryMethod.MODAL) 2 else 1,
                h.callbacks.count { it is ContentCloseEvent })
        } finally { release.complete(Unit); h.close() }
    }

    @Test fun openStepReplacesTheCurrentStepRegardlessOfCloseOnClick() = runBlocking {
        val failures = mutableListOf<String>()
        for (delivery in listOf(DeliveryMethod.FULL_SCREEN, DeliveryMethod.MODAL, DeliveryMethod.BOTTOM_SHEET)) {
            for (closeOnClick in listOf(null, true, false)) {
                val case = "$delivery closeOnClick=$closeOnClick"
                val native = delivery != DeliveryMethod.FULL_SCREEN
                val h = Harness(delivery = delivery, openStep = true, closeOnClick = closeOnClick)
                try {
                    val first = h.show()
                    val opening = h.openingFor(first)
                    if (native) h.drawModalStep() else h.drawContent()
                    h.awaitTrackingJobs()
                    val firstDialog = if (native) org.robolectric.shadows.ShadowDialog.getLatestDialog() else null
                    h.clickAction(inDialog = native)
                    h.drawModalStep()
                    repeat(30) { h.composeWithoutDrawing() }
                    h.awaitTrackingJobs(); h.flush()
                    val overlays = (h.context.window.decorView as ViewGroup).let { decor ->
                        (0 until decor.childCount).map { decor.getChildAt(it) }.filter { h.openingFor(it) != null }
                    }
                    if (first.isAttachedToWindow) failures += "$case step 1 overlay still attached"
                    if (firstDialog?.isShowing == true) failures += "$case step 1 dialog still showing"
                    if (overlays.size != 1 || h.openingFor(overlays.single()) !== opening) failures += "$case overlays=${overlays.size}"
                    if (h.callbacks.count { it is ContentCloseEvent } != 0 || h.paths.count { it == "/close" } != 0) failures += "$case step 1 reported a close"
                    var dismissedFirst: Boolean? = null
                    h.sdk.dismissInApp(h.content.contentId) { dismissedFirst = it }; h.flush()
                    if (dismissedFirst != false) failures += "$case step 1 still registered"

                    var dismissed: Boolean? = null
                    h.sdk.dismissInApp("step-two") { dismissed = it }
                    repeat(30) { h.composeWithoutDrawing() }
                    h.awaitTrackingJobs(); h.flush()
                    if (dismissed != true) failures += "$case step 2 dismiss=$dismissed"
                    if (h.callbacks.count { it is ContentCloseEvent } != 1 || h.paths.count { it == "/close" } != 1) failures += "$case closes after step 2=${h.paths.count { it == "/close" }}"
                    if (h.paths.count { it == "/visible" } > 1) failures += "$case visible=${h.paths.count { it == "/visible" }}"
                    if ((h.context.window.decorView as ViewGroup).let { d -> (0 until d.childCount).any { h.openingFor(d.getChildAt(it)) != null } }) failures += "$case overlay left after close"
                } finally { h.close() }
            }
        }
        assertEquals("Step replacement mismatch", emptyList<String>(), failures)
    }

    @Test fun openStepFromVisibleSnackbarToModalKeepsOneDurableOpening() = runBlocking {
        val h = Harness(TemplateSystemName.SNACKBAR_2, openStep = true)
        try {
            h.blockVisible = true
            val view = h.show()
            val opening = h.openingFor(view)
            assertNotNull("Snackbar must own the backend opening", opening)
            h.drawContent(); h.advanceWithoutDrawing(1100); h.awaitPath("/visible")
            h.clickAction(); h.drawModalStep(); h.advanceWithoutDrawing(1100)
            assertSame("OPEN_STEP must pass the exact same opening to the modal", opening, h.openingFor(h.currentOverlay()))
            assertEquals("Snackbar and modal step must share their WRIMP", 1, h.paths.count { it == "/visible" })
            assertEquals(1, h.store.all().size)
            assertEquals("snackbar", h.store.all().single().contentId)
        } finally { h.close() }
    }

    @Test fun snackbarMovesWhenStatusBarInsetsChange() = runBlocking {
        val h = Harness()
        try {
            h.show(); h.drawContent(); h.finishAnimations()
            val composeRoot = (h.currentOverlay() as ViewGroup).getChildAt(0)
            fun inset(top: Int) = android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, top, 0, 0))
                .setVisible(android.view.WindowInsets.Type.statusBars(), true).build()
            composeRoot.dispatchApplyWindowInsets(inset(72))
            h.finishAnimations(); h.drawContent()
            val gap = 8f * h.context.resources.displayMetrics.density
            assertEquals(72f + gap, h.snackbarTextBounds().top, 0.5f)
            composeRoot.dispatchApplyWindowInsets(inset(20))
            h.finishAnimations(); h.drawContent()
            assertEquals(20f + gap, h.snackbarTextBounds().top, 0.5f)
        } finally { h.close() }
    }

    @Test fun disposedSnackbarTimesOutAndReturnsBackToActivity() = runBlocking {
        val h = Harness()
        var activityBacks = 0
        h.context.onBackPressedDispatcher.addCallback(h.context, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { activityBacks++ }
        })
        try {
            val view = h.show(); h.drawContent()
            h.sdk.dispose()
            h.advanceWithoutDrawing(5000); h.finishAnimations()
            assertNull("Disposal must not strand the full-screen snackbar overlay", view.parent)
            h.context.onBackPressedDispatcher.onBackPressed()
            assertEquals("Back must reach the Activity after disposal and timeout", 1, activityBacks)
        } finally { h.close() }
    }

    @Test fun disposedSnackbarDuringExitStillRemovesOverlayAndReturnsBack() = runBlocking {
        val h = Harness()
        var activityBacks = 0
        h.context.onBackPressedDispatcher.addCallback(h.context, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { activityBacks++ }
        })
        try {
            val view = h.show(); h.drawContent()
            h.context.onBackPressedDispatcher.onBackPressed()
            h.sdk.dispose()
            h.finishAnimations()
            assertNull("An exit in progress must finish without the disposed SDK scope", view.parent)
            h.context.onBackPressedDispatcher.onBackPressed()
            assertEquals(1, activityBacks)
        } finally { h.close() }
    }

    @Test fun secondBackDuringSnackbarExitReachesActivity() = runBlocking {
        val h = Harness()
        var activityBacks = 0
        h.context.onBackPressedDispatcher.addCallback(h.context, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { activityBacks++ }
        })
        try {
            h.show(); h.drawContent()
            h.context.onBackPressedDispatcher.onBackPressed()
            h.composeWithoutDrawing()
            h.context.onBackPressedDispatcher.onBackPressed()
            assertEquals("The exiting snackbar must release Back", 1, activityBacks)
            h.finishAnimations()
        } finally { h.close() }
    }

    @Test fun recreationDuringSnackbarExitDoesNotReappearOrCloseTwice() = runBlocking {
        val h = Harness()
        try {
            val exitingView = h.show(); h.drawContent(); h.finishAnimations()
            h.context.onBackPressedDispatcher.onBackPressed()
            h.composeWithoutDrawing()
            assertTrue("The original mount must still animate its exit", exitingView.isAttachedToWindow)
            // Recreate before the 300 ms exit can finish.
            h.recreate()
            repeat(8) { h.composeWithoutDrawing() }
            val decor = h.context.window.decorView as ViewGroup
            assertFalse("A dismissed snackbar must not remount in the recreated Activity",
                (0 until decor.childCount).any { decor.getChildAt(it).tag == GRAVITY_OVERLAY_TAG })
            assertFalse("The closed presentation must release its registry entry", h.isRegistered())
            h.awaitPath("/close"); h.awaitTrackingJobs(); h.flush()
            assertEquals(1, h.callbacks.count { it is ContentImpressionEvent })
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            h.advanceWithoutDrawing(5000); h.finishAnimations(); h.awaitTrackingJobs()
            assertEquals("The old or remounted timer must not close again", 1,
                h.callbacks.count { it is ContentCloseEvent })
        } finally { h.close() }
    }

    @Test fun snackbarIsAnchoredAtTop() = runBlocking {
        for (template in listOf(TemplateSystemName.SNACKBAR_1, TemplateSystemName.SNACKBAR_2)) {
            val h = Harness(template)
            try {
                h.show(); h.drawContent()
                repeat(25) { h.composeWithoutDrawing() }
                h.drawContent()
                val bounds = h.snackbarTextBounds()
                val inset = h.context.window.decorView.rootWindowInsets
                    ?.getInsets(android.view.WindowInsets.Type.statusBars())?.top ?: 0
                val density = h.context.resources.displayMetrics.density
                assertTrue("$template is top anchored", bounds.top < h.context.window.decorView.height / 2)
                assertEquals("$template status bar plus 8 dp", inset + 8f * density, bounds.top, 0.5f)
                assertEquals("$template has one 16 dp side margin", 16f * density, bounds.left, 0.5f)
            } finally { h.close() }
        }
    }

    @Test fun dismissDuringEnterAnimationClosesOnce() = runBlocking {
        val h = Harness()
        try {
            val view = h.show()
            h.drawContent()
            h.advanceWithoutDrawing(50)
            val results = mutableListOf<Boolean>()
            h.sdk.dismissInApp(h.content.contentId) { results += it }
            h.flush(); h.awaitPath("/close"); h.awaitTrackingJobs()
            repeat(25) { h.composeWithoutDrawing() }
            assertEquals(listOf(true), results)
            assertNull(view.parent)
            assertEquals(1, h.callbacks.count { it is ContentCloseEvent })
            assertEquals(1, h.paths.count { it == "/close" })
            h.sdk.dismissInApp(h.content.contentId) { results += it }; h.flush()
            assertEquals(listOf(true, false), results)
        } finally { h.close() }
    }

    private class Harness(template: TemplateSystemName = TemplateSystemName.SNACKBAR_1, hasOnClose: Boolean = true, unknownActions: Boolean = false, frameUi: Boolean = true, openStep: Boolean = false, delivery: DeliveryMethod = DeliveryMethod.SNACK_BAR, hasVisibleUrl: Boolean = true, closeOnClick: Boolean? = null, buttonAction: String? = null, closeIcon: Boolean = false, formWindow: Boolean = false, targetTransform: (CampaignContent) -> CampaignContent = { it }) {
        private val reporting = GravitySDK.instance.errorReportingEnabled
        private val freshProcess = UserIdTestProcess.start()
        private val activity = Robolectric.buildActivity(ComponentActivity::class.java).apply {
            get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        }.setup()
        private val clock = BroadcastFrameClock()
        private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + clock)
        private var frameNanos = System.nanoTime()
        private val recomposer = Recomposer(scope.coroutineContext)
        // A recreated Activity gets a new decor; keep it on this test-owned frame clock.
        private val compositionHook = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, state: android.os.Bundle?) {
                a.window.decorView.compositionContext = recomposer
                // Hosts set their content in onCreate; that also installs the view-tree owners.
                (a as? ComponentActivity)?.setContentView(android.widget.FrameLayout(a))
            }
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, state: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        }
        val paths = CopyOnWriteArrayList<String>()
        val callbacks = CopyOnWriteArrayList<TrackingEvent>()
        val context get() = activity.get()
        suspend fun trackNewScreen() {
            sdk.trackView(PageContext(ContextType.OTHER, emptyList(), "/next-screen"), context)
            awaitTrackingJobs(); flush()
        }
        suspend fun pressBack() {
            activity.get().onBackPressedDispatcher.onBackPressed()
            if (content.deliveryMethod == DeliveryMethod.SNACK_BAR) finishAnimations()
        }
        @Volatile var blockVisible = false
        val release = CountDownLatch(1)
        private val server = HeadlessRecordingServer { path, _ ->
            paths += path
            if (path == "/visible" && blockVisible) check(release.await(30, TimeUnit.SECONDS))
            200 to "{}"
        }
        val sdk: GravitySDK
        val campaign: Campaign
        val content: CampaignContent
        private val campaignId = "snackbar-campaign"
        init {
            GravitySDK.instance.errorReportingEnabled = false
            activity.get().setContentView(android.widget.FrameLayout(activity.get()))
            activity.visible()
            activity.windowFocusChanged(true)
            server.start()
            GravitySDK.initialize(activity.get(), "snackbar-observation-${java.util.UUID.randomUUID()}", "section", { callbacks += it })
            sdk = GravitySDK.instance
            sdk.setOptions(null, null, server.url)
            runBlocking { sdk.restoreUserId("snackbar-user") }
            sdk.setUser("user", "session")
            // Direct backend tests bypass prepareAndShowBackendContent's durable-store load barrier.
            runBlocking(Dispatchers.IO) { store.load() }
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            activity.get().window.decorView.compositionContext = recomposer
            activity.get().application.registerActivityLifecycleCallbacks(compositionHook)
            content = CampaignContent("snackbar", template, delivery, "native", 1,
                Variables.fromJson(mapOf(
                    "frameUI" to (if (frameUi) mapOf("container" to mapOf("style" to emptyMap<String, Any>()), "close" to if (closeIcon) mapOf("onClick" to mapOf("action" to "open_step", "step" to 2, "closeOnClick" to closeOnClick)) else null) else null),
                    "elements" to listOf(mapOf("type" to "text", "text" to "Hello"),
                        mapOf("type" to "button", "text" to "Action", "onClick" to mapOf("action" to (buttonAction ?: if (openStep) "open_step" else "close"), "step" to 2, "copyData" to "copied", "event" to mapOf("type" to "test", "name" to "Submit"), "default" to mapOf("do" to listOf(mapOf("effect" to "none"))), "closeOnClick" to closeOnClick).filterValues { it != null })) + (if (formWindow) listOf(mapOf("type" to "text-input", "attributeName" to "answer")) else emptyList()),
                    "onImpression" to mapOf("action" to if (unknownActions) "future" else "impression"),
                    "onClose" to (if (hasOnClose) mapOf("action" to if (unknownActions) "future" else "close") else null)).filterValues { it != null }),
                null, null, null, listOf(
                    Event(Action.IMPRESSION, listOf("${server.url}/impression")),
                    Event(Action.VISIBLE_IMPRESSION, if (hasVisibleUrl) listOf("${server.url}/visible") else emptyList()),
                    Event(Action.CLOSE, listOf("${server.url}/close")),
                    Event(Action.SUBMIT_FORM, listOf("${server.url}/submit")),
                    Event(Action.COPY, listOf("${server.url}/copy")),
                    Event(Action.UNKNOWN, listOf("${server.url}/foreign"))))
            campaign = Campaign(null, listOf(CampaignVariation(campaignId, "e", "v", "d", listOf(content,
                targetTransform(content.copy(contentId = "step-two", step = 2, templateSystemName = null, deliveryMethod = DeliveryMethod.MODAL))))))
        }
        private var overlay: View? = null
        val store: VisibleImpressionStore get() {
            val field = GravitySDK::class.java.getDeclaredField("visibleImpressionStore\$delegate").apply { isAccessible = true }
            return (field.get(sdk) as Lazy<*>).value as VisibleImpressionStore
        }
        fun tryShow(opening: ModalImpressionSession? = null, content: CampaignContent = this.content): Boolean {
            if (content.variables?.onClose == null) assertFalse(content.rawVariables.containsKey("onClose"))
            val request = sdk.presentationGate.beginRequest("/snackbar", true)
            val reservation = sdk.presentationGate.reserve(campaignId, request) ?: return false
            return sdk.presentationGate.present(reservation, listOf(content.contentId)) {
                val shown = tryShowDirect(opening, content = content)
                if (shown) overlay = (activity.get().window.decorView as ViewGroup).getChildAt(0)
                shown
            }
        }
        fun isRegistered(): Boolean {
            val registry = GravitySDK::class.java.getDeclaredField("inAppPresentations")
                .apply { isAccessible = true }.get(sdk) as ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
            return registry.contains(content.contentId) || registry.containsCampaign(campaignId)
        }
        fun expireGateImmediately() {
            sdk.presentationGate.javaClass.getDeclaredField("acknowledgementTimeoutMillis")
                .apply { isAccessible = true }.setLong(sdk.presentationGate, 0)
        }
        fun resume() { activity.start().resume(); activity.windowFocusChanged(true); flush() }
        fun tryShowDirect(
            opening: ModalImpressionSession? = null,
            content: CampaignContent = this.content,
            campaign: Campaign = this.campaign,
        ): Boolean =
            GravitySDK::class.java.getDeclaredMethod("showBackendContent", Activity::class.java,
                CampaignContent::class.java, Campaign::class.java, Item::class.java, ModalImpressionSession::class.java)
                .apply { isAccessible = true }.invoke(sdk, activity.get(), content, campaign, null, opening) as Boolean
        @Suppress("UNCHECKED_CAST")
        fun show(opening: ModalImpressionSession? = null, durationSeconds: Number? = null): View {
            val displayed = if (durationSeconds == null) content else {
                val frame = content.rawVariables["frameUI"] as Map<String, Any?>
                content.copy(variables = Variables.fromJson(content.rawVariables + ("frameUI" to
                    (frame + ("params" to mapOf("duration" to durationSeconds))))))
            }
            assertTrue(tryShow(opening, displayed)); return requireNotNull(overlay)
        }
        suspend fun drawContent() {
            repeat(8) { composeWithoutDrawing() }
            drawView(requireNotNull(overlay))
        }
        suspend fun drawCurrentContent() {
            repeat(8) { composeWithoutDrawing() }
            drawView(currentOverlay())
        }
        private suspend fun drawView(view: View) {
            val width = activity.get().window.decorView.width
            val height = activity.get().window.decorView.height
            assertTrue("Real activity viewport must be laid out", width > 0 && height > 0)
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            view.viewTreeObserver.dispatchOnPreDraw()
            val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap)); bitmap.recycle()
            repeat(3) { composeWithoutDrawing() }
        }
        fun currentOverlay(): View = (activity.get().window.decorView as ViewGroup).getChildAt(0)
        fun snackbarTextBounds(): androidx.compose.ui.geometry.Rect {
            fun nodes(node: androidx.compose.ui.semantics.SemanticsNode): Sequence<androidx.compose.ui.semantics.SemanticsNode> = sequence {
                yield(node); node.children.forEach { yieldAll(nodes(it)) }
            }
            fun roots(view: View): Sequence<androidx.compose.ui.platform.ViewRootForTest> = sequence {
                if (view is androidx.compose.ui.platform.ViewRootForTest) yield(view)
                if (view is ViewGroup) repeat(view.childCount) { yieldAll(roots(view.getChildAt(it))) }
            }
            return roots(requireNotNull(overlay)).flatMap { nodes(it.semanticsOwner.unmergedRootSemanticsNode) }
                .single { node -> node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == "Hello" } == true }
                .boundsInWindow
        }
        fun openingFor(view: View): ModalImpressionSession? {
            val info = View::class.java.getDeclaredMethod("getListenerInfo").apply { isAccessible = true }.invoke(view)
            val field = info.javaClass.getDeclaredField("mOnAttachStateChangeListeners").apply { isAccessible = true }
            val listeners = field.get(info) as? List<*> ?: return null
            return listeners.filterNotNull().flatMap { listener ->
                listener.javaClass.declaredFields.map { it.isAccessible = true; it.get(listener) }
            }.filterIsInstance<ModalImpressionSession>().firstOrNull()
        }
        suspend fun clickAction(inDialog: Boolean = false, finishClosing: Boolean = true, closeIcon: Boolean = false): () -> Boolean {
            fun roots(view: View): Sequence<androidx.compose.ui.platform.ViewRootForTest> = sequence {
                if (view is androidx.compose.ui.platform.ViewRootForTest) yield(view)
                if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(roots(view.getChildAt(index)))
            }
            fun nodes(node: androidx.compose.ui.semantics.SemanticsNode): Sequence<androidx.compose.ui.semantics.SemanticsNode> = sequence {
                yield(node); node.children.forEach { yieldAll(nodes(it)) }
            }
            val rootView = if (inDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView else requireNotNull(overlay)
            val node = roots(rootView).flatMap { nodes(it.semanticsOwner.unmergedRootSemanticsNode) }
                .single { candidate ->
                    if (closeIcon) candidate.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick) &&
                        !candidate.config.contains(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) &&
                        candidate.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role) == null &&
                        nodes(candidate).none { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text) || it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.EditableText) }
                    else candidate.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button &&
                        nodes(candidate).any { child -> child.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == "Action" } == true }
                }
            val click = requireNotNull(node.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
            assertFalse("Action must be tappable", node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled))
            assertTrue(click.invoke())
            flush()
            if (finishClosing && content.deliveryMethod == DeliveryMethod.SNACK_BAR) finishAnimations()
            return click
        }
        suspend fun drawModalStep() {
            repeat(8) { composeWithoutDrawing() }
            withTimeout(30_000) {
                while (org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing != true) composeWithoutDrawing()
            }
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val decor = requireNotNull(dialog.window).decorView
            val root = View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)
            org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            repeat(8) { composeWithoutDrawing() }
            drawView(decor)
        }
        fun isOverlayAttached() = overlay?.isAttachedToWindow == true
        private var removedDuringConfigurationChange = false
        fun changingConfigurations() = removedDuringConfigurationChange
        fun hostRemove(removal: HostRemoval) {
            val removedActivity = activity.get()
            when (removal) {
                HostRemoval.OVERLAY -> (requireNotNull(overlay).parent as ViewGroup).removeView(overlay)
                HostRemoval.FINISH -> { activity.get().finish(); activity.pause().stop().destroy() }
                HostRemoval.DESTROY -> activity.pause().stop().destroy()
                HostRemoval.RECREATE -> activity.recreate()
                HostRemoval.DIALOG -> org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss()
            }
            removedDuringConfigurationChange = removedActivity.isChangingConfigurations
            flush()
        }
        fun recreate() {
            activity.recreate()
            activity.visible()
            activity.windowFocusChanged(true)
            flush()
            overlay = currentOverlay()
        }
        fun destroyActivity() { activity.pause().stop().destroy(); flush() }
        fun focus(value: Boolean) { activity.windowFocusChanged(value); flush() }
        fun background() { activity.pause().stop(); flush() }
        fun pauseAndResume() { activity.pause(); activity.resume(); flush() }
        fun reserveAgain() = sdk.presentationGate.reserve(campaignId, sdk.presentationGate.beginRequest("/snackbar", false))
        fun flush() = shadowOf(Looper.getMainLooper()).idle()
        suspend fun composeWithoutDrawing() {
            flush()
            // Deliver external focus/state writes to this test-owned recomposer explicitly.
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            flush()
            frameNanos += TimeUnit.MILLISECONDS.toNanos(16)
            clock.sendFrame(frameNanos)
            flush(); delay(5)
        }
        suspend fun advanceWithoutDrawing(millis: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
            composeWithoutDrawing()
        }
        suspend fun finishAnimations() { repeat(25) { composeWithoutDrawing() } }
        suspend fun awaitTrackingJobs() {
            withTimeout(30_000) {
                for ((owner, name) in listOf(ContentEventService.instance to "scope", sdk to "ioScope")) {
                    val jobs = (owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as CoroutineScope)
                        .coroutineContext[Job]!!.children.toList()
                    while (jobs.any { !it.isCompleted }) { flush(); delay(5) }
                    jobs.joinAll()
                }
            }
        }
        suspend fun awaitVisibleCallback() {
            withTimeout(30_000) {
                while (callbacks.none { it is ContentVisibleImpressionEvent }) { flush(); delay(5) }
            }
        }
        suspend fun awaitPath(path: String) {
            withTimeout(30_000) { while (path !in paths) { flush(); delay(5) } }
        }
        fun close() {
            release.countDown()
            sdk.dismissInApp("step-two"); flush()
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.dismiss()
            sdk.dispose(); UserIdTestProcess.stop(sdk)
            activity.get().application.unregisterActivityLifecycleCallbacks(compositionHook)
            recomposer.cancel(); scope.cancel()
            flush()
            if (!activity.get().isDestroyed) activity.pause().stop().destroy()
            server.stop(); GravitySDK.instance.errorReportingEnabled = reporting
        }
    }
}
