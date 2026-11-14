package ai.gravityfield.gravity_sdk.models

/** Optional /event delivery; mandatory visible-impression delivery has its own store. */
data class OfflineQueueSettings(
    val enabled: Boolean = true,
    val maxEntries: Int = 500,
    val maxAgeMillis: Long = 7 * 24 * 60 * 60 * 1000L,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxAgeMillis > 0) { "maxAgeMillis must be positive" }
    }
}
