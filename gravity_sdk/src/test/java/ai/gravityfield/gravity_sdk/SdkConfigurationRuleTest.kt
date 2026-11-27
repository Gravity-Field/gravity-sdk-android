package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.utils.SdkConfigurationSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

class SdkConfigurationRuleTest {
    @Test fun resetsConfigurationAfterSuccessfulTest() = evaluate(fails = false)

    @Test fun resetsConfigurationAfterFailedTest() = evaluate(fails = true)

    private fun evaluate(fails: Boolean) {
        val failure = AssertionError("fixture failure")
        val body = object : Statement() {
            override fun evaluate() {
                SdkConfiguration.update {
                    it.copy(options = Options(isReturnUserInfo = true), contentSettings = ContentSettings(skusOnly = true),
                        proxyUrl = "http://127.0.0.1:1234", errorReportingEnabled = true)
                }
                if (fails) throw failure
            }
        }
        try {
            val thrown = runCatching {
                SdkConfigurationRule().apply(body, Description.createTestDescription(javaClass, "fixture")).evaluate()
            }.exceptionOrNull()
            assertSame(if (fails) failure else null, thrown)
            val config = SdkConfiguration.snapshot
            assertEquals(Options(), config.options)
            assertEquals(ContentSettings(), config.contentSettings)
            assertNull(config.proxyUrl)
            assertFalse(config.errorReportingEnabled)
        } finally { SdkConfiguration.update { SdkConfigurationSnapshot(errorReportingEnabled = false) } }
    }
}
