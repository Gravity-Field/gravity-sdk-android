package ai.gravityfield.gravity_sdk.utils

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Tooltip reservations use the production gate; the fixture never drives a parallel model. */
class TooltipPresentationGateContractTest {
    private fun fixture(id: String): JSONObject {
        val vectors = JSONObject(javaClass.getResource("/tooltip/presentation-lifecycle.json")!!.readText()).getJSONArray("vectors")
        return (0 until vectors.length()).map { vectors.getJSONObject(it) }.single { it.getString("id") == id }
    }

    @Test fun life075AttachedCampaignCannotBeReservedAfterWrimpAckAndSixtySeconds() {
        val expected = fixture("LIFE-075").getJSONObject("expectedOutcome")
        var now = 0L
        val gate = InAppPresentationGate(now = { now })
        val reservation = requireNotNull(gate.reserve("campaign-A", gate.passiveRequest()))
        assertTrue(gate.present(reservation, listOf("tooltip-A")) { true })
        gate.attached("tooltip-A")
        gate.visibleDurable("tooltip-A", "delivery-A")
        gate.acknowledgedCampaign("campaign-A", "delivery-A")
        now = 61_000
        assertEquals(expected.getBoolean("reservationAccepted"), gate.reserve("campaign-A", gate.passiveRequest()) != null)
        assertEquals("campaign-A", gate.campaignId("tooltip-A"))
    }

    @Test fun attachedTooltipDoesNotExpireEvenWhenDurableProtectionIntervalHasPassed() {
        var now = 0L
        val gate = InAppPresentationGate(now = { now })
        val reservation = requireNotNull(gate.reserve("campaign", gate.passiveRequest()))
        assertTrue(gate.present(reservation, listOf("tooltip")) { true })
        gate.attached("tooltip")
        gate.visibleDurable("tooltip", "delivery")
        now = VisibleImpressionStore.PROTECTION_MILLIS + 1
        assertNull(gate.reserve("campaign", gate.passiveRequest()))
        assertEquals("campaign", gate.campaignId("tooltip"))
    }

    @Test fun attachedButNotYetVisibleTooltipRemainsOwnedAcrossScreenRequest() {
        val gate = InAppPresentationGate()
        gate.beginRequest("home", false)
        val reservation = requireNotNull(gate.reserve("campaign", gate.passiveRequest()))
        assertTrue(gate.present(reservation, listOf("tooltip")) { true })
        gate.attached("tooltip")
        val nextScreen = gate.beginRequest("next", true)
        assertNull("C-020: attached reservation ends only at physical detach", gate.reserve("campaign", nextScreen))
        assertEquals("campaign", gate.campaignId("tooltip"))
    }

    @Test fun unshownDetachReleasesReservationAndStaleDetachCannotReleaseReplacement() {
        val gate = InAppPresentationGate()
        val request = gate.passiveRequest()
        val first = requireNotNull(gate.reserve("campaign", request))
        assertTrue(gate.present(first, listOf("old")) { true })
        gate.attached("old")
        gate.detached("old")
        val second = requireNotNull(gate.reserve("campaign", gate.passiveRequest()))
        assertTrue(gate.present(second, listOf("new")) { true })
        gate.attached("new")
        gate.detached("old")
        assertNull(gate.reserve("campaign", gate.passiveRequest()))
        assertEquals("campaign", gate.campaignId("new"))
    }

    @Test fun life056RecreationCannotBypassPendingDurableWrimp() {
        val expected = fixture("LIFE-056").getJSONObject("expectedOutcome")
        var pending = false
        val gate = InAppPresentationGate(deliveryPending = { pending && it == "campaign" })
        val old = requireNotNull(gate.reserve("campaign", gate.passiveRequest()))
        assertTrue(gate.present(old, listOf("old-tooltip")) { true })
        gate.attached("old-tooltip")
        gate.visibleDurable("old-tooltip", "delivery")
        pending = true
        gate.detached("old-tooltip")
        assertEquals(expected.getBoolean("newTooltipShown"), gate.reserve("campaign", gate.passiveRequest()) != null)
    }

    @Test fun passiveAnchorSnapshotDoesNotChangeTrackedScreenOrInvalidateAutomaticRequest() {
        val gate = InAppPresentationGate()
        val automatic = gate.beginRequest("tracked-screen", false)
        val anchor = gate.passiveRequest()
        assertTrue(gate.isCurrent(automatic))
        assertEquals(automatic.screen, anchor.screen)
        gate.beginRequest("tracked-screen", false)
        assertTrue("C-020: another same-screen automatic fetch is not route loss", gate.isCurrent(anchor))
        gate.beginRequest("different-event-context", false)
        assertTrue("C-020: event context alone is not a host route change",gate.isCurrent(anchor))
        gate.beginRequest("different-screen", true)
        assertFalse(gate.isCurrent(anchor))
    }

    @Test fun acknowledgedAttachedTooltipKeepsOwnershipUntilDetachThenAllowsFreshServerRequest() {
        val gate=InAppPresentationGate()
        val reservation=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(reservation,listOf("tooltip")) { true })
        gate.attached("tooltip")
        gate.visibleDurable("tooltip","delivery")
        gate.acknowledgedCampaign("campaign","delivery")
        assertNull(gate.reserve("campaign",gate.passiveRequest()))
        gate.detached("tooltip")
        assertNotNull("Acknowledgement plus physical removal releases the finished opening",gate.reserve("campaign",gate.passiveRequest()))
    }

    @Test fun abandonedWrimpCannotReleaseAttachedTooltipButDetachReleasesIt() {
        val gate=InAppPresentationGate()
        val reservation=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(reservation,listOf("tooltip")) { true })
        gate.attached("tooltip")
        gate.visibleDurable("tooltip","delivery")
        gate.deliveryAbandoned("tooltip","delivery")
        assertNull("Permanent transport failure cannot permit replacing a still-attached same campaign",gate.reserve("campaign",gate.passiveRequest()))
        gate.detached("tooltip")
        assertNotNull(gate.reserve("campaign",gate.passiveRequest()))
    }

    @Test fun transferredOpeningStaysReservedUntilBothSourceAndDestinationPhysicallyDetach() {
        val gate=InAppPresentationGate()
        val reservation=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(reservation,listOf("source","destination")) { true })
        gate.attached("source")
        gate.attached("destination")
        gate.visibleDurable("source","delivery")
        gate.acknowledgedCampaign("campaign","delivery")
        gate.detached("source")
        assertNull("C-020/C-024: source removal must retain the destination's opening",gate.reserve("campaign",gate.passiveRequest()))
        gate.detached("destination")
        assertNotNull(gate.reserve("campaign",gate.passiveRequest()))
    }

    @Test fun duplicateContentAttachmentsRequireBalancedPhysicalDetachCounts() {
        val gate=InAppPresentationGate()
        val reservation=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(reservation,listOf("content")) { true })
        gate.attached("content")
        gate.attached("content")
        gate.visibleDurable("content","delivery")
        gate.acknowledgedCampaign("campaign","delivery")
        gate.detached("content")
        assertNull("A second same-content host is still physically attached",gate.reserve("campaign",gate.passiveRequest()))
        gate.detached("content")
        assertNotNull(gate.reserve("campaign",gate.passiveRequest()))
    }

    @Test fun canceledOldOverlayCannotDetachNewReservationForSameContent() {
        val gate=InAppPresentationGate()
        val old=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(old,listOf("content")) { true })
        gate.cancel(old)
        val newer=requireNotNull(gate.reserve("campaign",gate.passiveRequest()))
        assertTrue(gate.present(newer,listOf("content")) { true })
        gate.attached("content")
        gate.detached("content",old)
        assertNull("Old physical cleanup belongs to another reservation",gate.reserve("campaign",gate.passiveRequest()))
        gate.detached("content",newer)
        assertNotNull(gate.reserve("campaign",gate.passiveRequest()))
    }

    @Test fun modalAndTooltipShareOneCampaignReservation() {
        val gate = InAppPresentationGate()
        val modal = requireNotNull(gate.reserve("same-campaign", gate.beginRequest("home", false)))
        assertNull(gate.reserve("same-campaign", gate.passiveRequest()))
        gate.cancel(modal)
        assertNotNull(gate.reserve("same-campaign", gate.passiveRequest()))
    }
}
