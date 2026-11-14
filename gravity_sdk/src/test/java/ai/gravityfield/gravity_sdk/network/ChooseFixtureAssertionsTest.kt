package ai.gravityfield.gravity_sdk.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChooseFixtureAssertionsTest {
    @Test fun newExpectedOutcomeCannotPassWithoutAnAssertionOrExplicitAdaptation() {
        val fixture = JSONObject(javaClass.getResource("/feature-parity/choose.json")!!.readText()).getJSONArray("vectors").getJSONObject(0)
        fixture.getJSONObject("expectedOutcome").put("unknown_acceptance_requirement", true)
        val failure = assertThrows(AssertionError::class.java) { ChooseContractFixtureTest("CHOOSE-001", fixture).contractVector() }
        assertTrue(failure.message.orEmpty().contains("unknown_acceptance_requirement"))
    }
}
