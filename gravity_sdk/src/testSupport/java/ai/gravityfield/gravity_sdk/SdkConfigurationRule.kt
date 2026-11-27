package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.utils.SdkConfigurationSnapshot
import org.junit.rules.ExternalResource

/** Each test owns the process configuration until its teardown finishes. */
class SdkConfigurationRule : ExternalResource() {
    override fun after() {
        SdkConfiguration.update { SdkConfigurationSnapshot(errorReportingEnabled = false) }
    }
}
