package ai.gravityfield.gravity_sdk.models

/**
 * Offline delivery of `/event` requests, set through [ai.gravityfield.gravity_sdk.GravitySDK.offlineQueueSettings].
 * Mandatory visible-impression (WRIMP) delivery has its own store and does not depend on these settings.
 *
 * @property enabled when false, each new event gets one online attempt and is not written to disk;
 *   events already queued stay on disk and are not sent until it is true again.
 * @property maxEntries the most events kept per API key and section; the oldest go first.
 * @property maxAgeMillis how long a queued event is kept before it is dropped unsent.
 *
 * Compared by value. There is no `copy`: create a new instance.
 *
 * @throws IllegalArgumentException when [maxEntries] or [maxAgeMillis] is not positive, in every build.
 */
// A plain class without `copy` or `componentN`, so fields can be added without breaking callers:
// a new field goes through a new secondary constructor, and this primary constructor stays as it is.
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
