package ai.gravityfield.gravity_sdk.utils

import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.Options

internal data class SdkConfigurationSnapshot(
    val options: Options = Options(),
    val contentSettings: ContentSettings = ContentSettings(),
    val proxyUrl: String? = null,
    val errorReportingEnabled: Boolean = true,
)

/** Process configuration survives SDK replacement; each reader sees one complete update. */
internal object SdkConfiguration {
    private val lock = Any()
    @Volatile var snapshot = SdkConfigurationSnapshot()
        private set

    fun update(transform: (SdkConfigurationSnapshot) -> SdkConfigurationSnapshot): SdkConfigurationSnapshot =
        synchronized(lock) { transform(snapshot).also { snapshot = it } }
}
