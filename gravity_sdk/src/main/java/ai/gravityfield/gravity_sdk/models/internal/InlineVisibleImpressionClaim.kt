package ai.gravityfield.gravity_sdk.models.internal

/** Shared by host reports and SDK placements holding the same loaded content. */
internal class InlineVisibleImpressionClaim {
    enum class HostReport { UNMANAGED, FIRST, DUPLICATE }
    data class HostClaim(val report: HostReport, val ticket: Long)

    private var managed = false
    private var reported = false
    private var sdkNotified = false
    private var generation = 0L

    @Synchronized fun register(reset: Boolean = false) {
        managed = true
        if (reset) {
            reported = false
            sdkNotified = false
            generation++
        }
    }

    @Synchronized fun claimSdk(): Long? {
        managed = true
        if (reported) return null
        reported = true
        return ++generation
    }

    @Synchronized fun claimSdkCallback(): Boolean {
        if (sdkNotified) return false
        sdkNotified = true
        return true
    }

    @Synchronized fun claimHost(): HostClaim {
        if (!managed) {
            // A headless response can later be adopted by a cached placement.
            if (!reported) { reported = true; generation++ }
            return HostClaim(HostReport.UNMANAGED, generation)
        }
        val ticket = claimSdk() ?: return HostClaim(HostReport.DUPLICATE, generation)
        return HostClaim(HostReport.FIRST, ticket)
    }

    @Synchronized fun release(ticket: Long) {
        if (generation == ticket) reported = false
    }
}
