package ai.gravityfield.gravity_sdk.utils

import org.junit.Assert.*
import org.junit.Test

class ModalImpressionSessionTest {
    @Test fun lastDetachDuringRejectedEnqueueReleasesReservation() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val abandons = java.util.concurrent.atomic.AtomicInteger()
        val opening = ModalImpressionSession {
            entered.countDown()
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            false
        }
        opening.attach()
        val frame = Thread { opening.contentFrame(true) }.apply { isDaemon = true }
        try {
            frame.start()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            opening.detach { abandons.incrementAndGet() }
            assertEquals(0, abandons.get())
            release.countDown(); frame.join(5000)
            assertFalse(frame.isAlive)
            assertEquals("Rejected enqueue must release the detached opening", 1, abandons.get())
            assertTrue(opening.isAbandoned)
            assertFalse(opening.hasFired)
        } finally { release.countDown() }
    }

    @Test fun userInvalidationCannotDeadlockWithFirstFrame() {
        val gate = InAppPresentationGate()
        val gateHeld = java.util.concurrent.CountDownLatch(1)
        val enqueueEntered = java.util.concurrent.CountDownLatch(1)
        val opening = ModalImpressionSession {
            enqueueEntered.countDown()
            gate.scoped { true }
        }
        val invalidator = Thread {
            gate.scoped {
                gateHeld.countDown()
                check(enqueueEntered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                opening.invalidate()
            }
        }.apply { isDaemon = true }
        val frame = Thread { opening.contentFrame(true) }.apply { isDaemon = true }
        invalidator.start()
        assertTrue(gateHeld.await(2, java.util.concurrent.TimeUnit.SECONDS))
        frame.start()
        invalidator.join(2000)
        frame.join(2000)
        assertFalse("User invalidation and first frame deadlocked", invalidator.isAlive || frame.isAlive)
        assertTrue(opening.hasFired)
    }

    private fun fastClose(delayMillis: Long) = kotlinx.coroutines.runBlocking {
        var count = 0
        var acceptedBeforeDismiss = false
        val opening = ModalImpressionSession { count++; true }
        opening.attach()
        opening.frameDrawn(active = true) // Confirmed content draw; detector's posted callback is pending.
        kotlinx.coroutines.delay(delayMillis)
        val presentation = InAppPresentation(performDismiss = { complete ->
            opening.explicitClose()
            acceptedBeforeDismiss = opening.hasFired
            opening.detach { fail("Visible opening must keep protection") }
            complete(true)
        }, didDismiss = {})
        presentation.close()
        opening.contentFrame(active = true) // Delayed detector / next step of this opening.
        presentation.close()
        assertTrue(acceptedBeforeDismiss)
        assertEquals(1, count)
    }

    @Test fun explicitCloseAt100msEnqueuesBeforeDismissal() = fastClose(100)
    @Test fun explicitCloseAt200msEnqueuesBeforeDismissal() = fastClose(200)
    @Test fun explicitCloseAt300msEnqueuesBeforeDismissal() = fastClose(300)
    @Test fun explicitCloseAt400msEnqueuesBeforeDismissal() = fastClose(400)

    @Test fun stepReplacementKeepsOneOpeningAndDoesNotAbandonItsReservation() {
        var count = 0
        var abandoned = 0
        val opening = ModalImpressionSession { count++; true }
        opening.attach()
        opening.attach() // Prepared next step mounts before old step is removed.
        opening.detach { abandoned++ }
        assertEquals(0, abandoned)
        opening.contentFrame(active = true)
        opening.contentFrame(active = true)
        opening.detach { abandoned++ }
        assertEquals(0, abandoned)
        assertEquals(1, count)
    }

    @Test fun navigationWithoutAppearanceReleasesReservationWithoutImpression() {
        val gate = InAppPresentationGate()
        val request = gate.beginRequest("home", true)
        val reservation = requireNotNull(gate.reserve("campaign", request))
        gate.present(reservation, listOf("content")) { true }
        var count = 0
        val opening = ModalImpressionSession { count++; true }
        opening.attach()
        opening.detach { gate.closed("content") }
        assertEquals(0, count)
        assertNotNull(gate.reserve("campaign", request))
    }

    @Test fun noFrameOrInactiveFrameDoesNotCountAsAppearance() {
        var count = 0
        val opening = ModalImpressionSession { count++; true }
        opening.explicitClose()
        opening.contentFrame(active = false)
        opening.explicitClose()
        assertEquals(0, count)
        assertFalse(opening.hasFired)
    }

    @Test fun failedWrimpAfterAppearanceDoesNotAbandonOnBackground() {
        val opening = ModalImpressionSession { false }
        opening.attach()
        opening.frameDrawn(active = true)
        var removed = false
        opening.background { removed = true }
        assertFalse(opening.hasFired)
        assertTrue(opening.hasAppeared)
        assertFalse(opening.isAbandoned)
        assertFalse(removed)
    }

    @Test fun rejectedEnqueueCanBeRetriedByCloseWithoutDuplicateAfterSuccess() {
        var attempts = 0
        val opening = ModalImpressionSession { ++attempts > 1 }
        opening.contentFrame(active = true)
        assertFalse(opening.hasFired)
        opening.explicitClose()
        assertTrue(opening.hasFired)
        opening.explicitClose()
        assertEquals(2, attempts)
    }
    @Test fun backgroundOrNavigationAfterDrawBeforeConfirmationCannotFireLateCallbacks() {
        var count = 0
        var released = 0
        val opening = ModalImpressionSession { count++; true }
        opening.attach()
        opening.frameDrawn(active = true)
        opening.detach { released++ }
        opening.contentFrame(active = true) // Stale posted callback after disposal.
        opening.explicitClose() // Stale registry callback after disposal.
        assertEquals(0, count)
        assertEquals(1, released)
    }

    @Test fun countedOpeningSurvivesBackgroundAndStillClosesOnceExplicitly() {
        var impressions = 0
        var closes = 0
        val opening = ModalImpressionSession { impressions++; true }
        opening.attach()
        opening.contentFrame(active = true)
        opening.background { closes++ }
        assertEquals(0, closes)
        assertFalse(opening.isAbandoned)
        opening.contentFrame(active = true)
        opening.explicitClose()
        assertEquals(1, impressions)
    }

    @Test fun unappearedBackgroundCloseRunsCloseSemanticsWithoutCreatingAnImpression() {
        var impressions = 0
        var closes = 0
        var released = 0
        val opening = ModalImpressionSession { impressions++; true }
        opening.attach()
        opening.background {
            opening.explicitClose() // Same production dismissal handler; the fallback must be disabled.
            opening.detach { released++ }
            closes++
        }
        opening.background { closes++ }
        opening.contentFrame(active = true)
        assertEquals(0, impressions)
        assertEquals(1, closes)
        assertEquals(1, released)
    }

}
