package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.TooltipSettings
import ai.gravityfield.gravity_sdk.utils.TooltipLifecycle
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TooltipLifecycleContractTest {
    private fun fixtures(): List<JSONObject> {
        val json = javaClass.getResource("/tooltip/presentation-lifecycle.json")!!.readText()
        val vectors = JSONObject(json).getJSONArray("vectors")
        return (0 until vectors.length()).map(vectors::getJSONObject)
    }

    @Test fun sharedTooltipTimerCloseAndInputVectorsUseProductionOwner() {
        val supported = setOf("LIFE-055") + (61..73).map { "LIFE-%03d".format(it) }
        val selected = fixtures().filter { it.getString("id") in supported }
        assertEquals(supported, selected.map { it.getString("id") }.toSet())
        selected.forEach { vector ->
            val id = vector.getString("id")
            val input = vector.getJSONObject("input")
            val expected = vector.getJSONObject("expectedOutcome")
            var clock = 0L
            var removals = 0
            var closeCallbacks = 0
            var reports = 0
            lateinit var lifecycle: TooltipLifecycle
            val timerMillis = input.optLong("autoDismissMillis", if (input.optString("dismissReason") == "timer") 1 else 0)
            lifecycle = TooltipLifecycle(
                TooltipSettings(
                    showBackdrop = input.optBoolean("backdrop", false),
                    dismissOnTapOutside = input.optBoolean("dismissOnTapOutside", true),
                    autoDismissSeconds = timerMillis / 1000.0,
                ),
                now = { clock },
                remove = { removals++ },
                closed = { report ->
                    reports++
                    if (report) closeCallbacks++
                    if (id == "LIFE-066") assertFalse("$id: callback reentry", lifecycle.dismiss())
                },
            )
            assertTrue("$id: first attachment", lifecycle.attach())
            val actual = JSONObject()
            when {
                id == "LIFE-055" -> {
                    val firstDeadline = lifecycle.deadline
                    clock = 100
                    assertFalse(lifecycle.checkDeadline())
                    clock = 200
                    assertTrue(lifecycle.checkDeadline())
                    clock = 500
                    assertFalse(lifecycle.attach())
                    assertFalse(lifecycle.checkDeadline())
                    actual.put("timerRestarted", lifecycle.deadline != firstDeadline)
                }
                input.has("gesture") -> {
                    val consumed = lifecycle.pointerDown(inside = false)
                    actual.put("closesAtPointerDown", lifecycle.isClosed)
                    actual.put("hostReceivesSameGesture", !consumed)
                }
                input.optString("action") == "system_back" -> {
                    actual.put("tooltipConsumesBack", lifecycle.back())
                    if (input.optBoolean("hostRouteLost", false)) lifecycle.dismiss()
                }
                input.optString("dismissReason") == "timer" -> {
                    clock = timerMillis
                    assertTrue(lifecycle.checkDeadline())
                }
                input.optString("dismissReason") == "outside_pointer" -> lifecycle.pointerDown(inside = false)
                else -> assertTrue("$id: close initiation", lifecycle.dismiss())
            }
            actual.put("closeCallbacks", closeCallbacks)
            if (expected.has("physicalRemovals")) actual.put("physicalRemovals", removals)
            // These close fixtures have no configured onClose or URLs; the owner only reports closure.
            if (expected.has("trackingUrls")) {
                assertTrue(input.isNull("onClose"))
                assertEquals(0, input.getJSONArray("events").length())
                actual.put("trackingUrls", JSONArray())
            }
            val keys = expected.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                assertEquals("$id.$key", expected.get(key).toString(), actual.get(key).toString())
            }
            assertEquals("$id: physical closure callback once", if (lifecycle.isClosed) 1 else 0, reports)
            assertEquals("$id: physical removal once", if (lifecycle.isClosed) 1 else 0, removals)
            if (lifecycle.isClosed) assertFalse("$id: repeated close", lifecycle.dismiss())
        }
    }

    @Test fun insidePointerNeverDismissesRegardlessOfOutsidePolicy() {
        for (backdrop in listOf(false, true)) {
            var removals = 0
            val lifecycle = TooltipLifecycle(TooltipSettings(showBackdrop = backdrop), { 0 }, { removals++ }, {})
            lifecycle.attach()
            assertTrue(lifecycle.pointerDown(inside = true))
            assertFalse(lifecycle.isClosed)
            assertEquals(0, removals)
        }
    }

    @Test fun neverAttachedMeasurementCannotConsumeInputOrBackOrReportClose() {
        var removals = 0
        val reports = mutableListOf<Boolean>()
        val lifecycle = TooltipLifecycle(TooltipSettings(showBackdrop = true), { 0 }, { removals++ }, reports::add)
        assertFalse(lifecycle.pointerDown(inside = false))
        assertFalse(lifecycle.pointerDown(inside = true))
        assertFalse(lifecycle.back())
        assertFalse(lifecycle.checkDeadline())
        assertTrue(lifecycle.dismiss())
        assertFalse(lifecycle.attach())
        assertEquals(listOf(false), reports)
        assertEquals(1, removals)
    }

    @Test fun silentIdentityInvalidationRemovesAndCancelsOldDeadlineWithoutCloseReport() {
        var clock = 10L
        var removals = 0
        val reports = mutableListOf<Boolean>()
        val lifecycle = TooltipLifecycle(TooltipSettings(autoDismissSeconds = .25), { clock }, { removals++ }, reports::add)
        lifecycle.attach()
        assertEquals(260, lifecycle.deadline)
        assertTrue(lifecycle.dismiss(silent = true))
        clock = 500
        assertFalse(lifecycle.checkDeadline())
        assertFalse(lifecycle.pointerDown(inside = false))
        assertFalse(lifecycle.back())
        assertEquals(listOf(false), reports)
        assertEquals(1, removals)
    }

    @Test fun deadlineIsFractionalMonotonicAndNeverResetByRepeatedAttachment() {
        var clock = 100L
        var removals = 0
        val lifecycle = TooltipLifecycle(TooltipSettings(autoDismissSeconds = .25), { clock }, { removals++ }, {})
        assertTrue(lifecycle.attach())
        assertEquals(350, lifecycle.deadline)
        clock = 349
        assertFalse(lifecycle.attach())
        assertFalse(lifecycle.checkDeadline())
        assertEquals(350, lifecycle.deadline)
        clock = 350
        assertTrue(lifecycle.checkDeadline())
        assertFalse(lifecycle.checkDeadline())
        assertEquals(1, removals)
    }

    @Test fun deadlineOverflowSaturatesAndDisabledValuesNeverExpire() {
        var clock = Long.MAX_VALUE - 10
        val saturated = TooltipLifecycle(TooltipSettings(autoDismissSeconds = Double.MAX_VALUE), { clock }, {}, {})
        assertTrue(saturated.attach())
        assertEquals(Long.MAX_VALUE, saturated.deadline)
        assertFalse(saturated.checkDeadline())
        clock = Long.MAX_VALUE
        assertTrue(saturated.checkDeadline())
        for (seconds in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val disabled = TooltipLifecycle(TooltipSettings(autoDismissSeconds = seconds), { clock }, {}, {})
            assertTrue(disabled.attach())
            assertEquals(0, disabled.deadline)
            assertFalse(disabled.checkDeadline())
        }
    }

    @Test fun physicalRemovalCanReenterBeforeCloseCallbackWithoutTakingOwnershipAgain() {
        var removals = 0
        var callbacks = 0
        lateinit var lifecycle: TooltipLifecycle
        lifecycle = TooltipLifecycle(TooltipSettings(), { 0 }, {
            removals++
            assertTrue(lifecycle.isClosed)
            assertFalse(lifecycle.dismiss())
        }, {
            assertTrue(it)
            callbacks++
            assertFalse(lifecycle.dismiss())
        })
        lifecycle.attach()
        assertTrue(lifecycle.dismiss())
        assertEquals(1, removals)
        assertEquals(1, callbacks)
    }
}
