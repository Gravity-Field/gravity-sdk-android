package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.MalformedProductFixture
import ai.gravityfield.gravity_sdk.SdkConfigurationRule
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MalformedProductSlotsWireTest {
    @get:Rule val configuration = SdkConfigurationRule()
    @Test fun mergedChooseKeepsProductsAndItsValidNeighbour() = runTest {
        val response = MalformedProductFixture.response(listOf(MalformedProductFixture.slot(0), false, MalformedProductFixture.slot(2)))
        val neighbour = MalformedProductFixture.response(emptyList<Any?>(), selector = "b")["data"]!!.single()
        val body = JSONObject(response + ("data" to (response["data"]!! + neighbour))).toString()
        ChooseBatchingWireTest.Harness(this) { 200 to body }.use { harness ->
            harness.warm()
            val a = async { harness.fetch("a") }
            val b = async { harness.fetch("b") }
            assertEquals(listOf(0, 2), a.await()!!.data.single().payload.single().contents.single().products!!.slots!!.map { it.strId })
            assertEquals("products", b.await()!!.data.single().payload.single().contents.single().contentId)
            assertEquals(1, harness.bodies.size)
        }
    }
}
