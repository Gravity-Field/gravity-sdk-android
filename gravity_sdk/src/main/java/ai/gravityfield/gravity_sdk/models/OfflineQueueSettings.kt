package ai.gravityfield.gravity_sdk.models

/**
 * Optional /event delivery; mandatory visible-impression delivery has its own store.
 *
 * A plain class with value equality, without `copy` or `componentN`, so fields can be added later
 * without breaking callers. A new field goes through a new secondary constructor: this primary
 * constructor stays as it is.
 *
 * @throws IllegalArgumentException when [maxEntries] or [maxAgeMillis] is not positive, in every build.
 */
class OfflineQueueSettings(
    val enabled: Boolean = true,
    val maxEntries: Int = 500,
    val maxAgeMillis: Long = 7 * 24 * 60 * 60 * 1000L,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxAgeMillis > 0) { "maxAgeMillis must be positive" }
    }

    override fun equals(other: Any?): Boolean = this === other || other is OfflineQueueSettings &&
        enabled == other.enabled && maxEntries == other.maxEntries && maxAgeMillis == other.maxAgeMillis

    override fun hashCode(): Int = (enabled.hashCode() * 31 + maxEntries) * 31 + maxAgeMillis.hashCode()

    override fun toString(): String =
        "OfflineQueueSettings(enabled=$enabled, maxEntries=$maxEntries, maxAgeMillis=$maxAgeMillis)"
}
