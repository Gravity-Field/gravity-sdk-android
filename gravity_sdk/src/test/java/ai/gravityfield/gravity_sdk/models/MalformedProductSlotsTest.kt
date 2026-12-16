package ai.gravityfield.gravity_sdk.models

import ai.gravityfield.gravity_sdk.MalformedProductFixture
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.LogLevel
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedProductSlotsTest {
    @get:Rule val configuration = SdkConfigurationRule()
    private val original = Logger.logLevel
    @Before fun setup() {
        GravitySDK.instance.errorReportingEnabled = false
        GravitySDK.initialize(RuntimeEnvironment.getApplication(), "slots-parser", "slots-parser", {})
        Logger.configure(LogLevel.DEBUG)
        ShadowLog.clear()
    }
    @After fun cleanup() { GravitySDK.instance.dispose(); Logger.configure(original); ShadowLog.clear() }
    private fun parsed(slots: Any?) = ContentResponse.fromJson(MalformedProductFixture.response(slots))
        .data.single().payload.single().contents.single().products!!

    @Test fun badFirstMiddleOrLastSlotsKeepOrderAndTheirOwnTracking() {
        for (index in 0..2) for (bad in listOf(null, 42, "secret-response-value", emptyList<Any?>(),
            MalformedProductFixture.slot(index) - "strId")) {
            val input = (0..2).map { if (it == index) bad else MalformedProductFixture.slot(it) }
            val kept = parsed(input).slots!!
            assertEquals((0..2).filter { it != index }, kept.map { it.strId })
            for (slot in kept) {
                assertEquals("s${slot.strId}", slot.slotId)
                assertEquals("Product ${slot.strId}", slot.item["label"])
                assertEquals("http://127.0.0.1/product-visible-${slot.strId}", slot.events!!.first().urls.single())
                assertEquals("http://127.0.0.1/product-click-${slot.strId}", slot.events.last().urls.single())
            }
            assertEquals(listOf("[ContentResponse] Skipping malformed product slot"), ShadowLog.getLogs().map { it.msg })
            assertTrue(ShadowLog.getLogs().all { it.throwable == null })
            ShadowLog.clear()
        }
    }
    @Test fun allBadSlotsProduceTheSameProductsAsAValidEmptyList() {
        val expected = parsed(emptyList<Any?>())
        val actual = parsed(listOf(null, 42, MalformedProductFixture.slot(0) - "strId"))
        assertEquals(expected, actual)
        assertEquals(3, ShadowLog.getLogs().size)
    }
    @Test fun requiredSlotFieldsRemainRequired() {
        for (field in listOf("item", "fallback", "strId")) {
            val actual = parsed(listOf(MalformedProductFixture.slot(0), MalformedProductFixture.slot(1) - field))
            assertEquals(listOf(0), actual.slots!!.map { it.strId })
        }
    }
    @Test fun brokenRequiredProductsStillDiscardTheirContent() {
        for (field in listOf("strategyId", "fallback")) {
            val content = MalformedProductFixture.content(emptyList<Any?>()) +
                ("products" to (MalformedProductFixture.products(emptyList<Any?>()) - field))
            assertThrows(Exception::class.java) { CampaignContent.fromJson(content) }
        }
    }
    @Test fun nonListSlotsRetainExistingNullBehaviour() {
        for (bad in listOf(42, true, "secret-response-value", emptyMap<String, Any?>())) assertNull(parsed(bad).slots)
        assertTrue(ShadowLog.getLogs().isEmpty())
    }
    @Test fun absentAndNullSlotsRemainNull() {
        assertNull(Products.fromJson(MalformedProductFixture.products(null)).slots)
        assertNull(Products.fromJson(MalformedProductFixture.products(null) - "slots").slots)
    }
}
