package ai.gravityfield.gravity_sdk.models.internal

import ai.gravityfield.gravity_sdk.network.ReportPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared by host reports and SDK placements holding the same loaded content. */
internal class InlineVisibleImpressionClaim {
    enum class HostReport { UNMANAGED, FIRST, DUPLICATE }
    data class SdkClaim(val ticket: Long, val delivery: UrlDelivery)
    data class HostClaim(val report: HostReport, val ticket: Long, val delivery: UrlDelivery)

    private var managed = false
    private var reported = false
    private var sdkNotified = false
    private var generation = 0L
    private var delivery = UrlDelivery()

    @Synchronized fun register(reset: Boolean = false) {
        managed = true
        if (reset) {
            reported = false
            sdkNotified = false
            generation++
            delivery = UrlDelivery()
        }
    }

    @Synchronized fun claimSdk(): SdkClaim? {
        managed = true
        if (reported) return null
        reported = true
        return SdkClaim(++generation, delivery)
    }

    @Synchronized fun claimSdkCallback(): Boolean {
        if (sdkNotified) return false
        sdkNotified = true
        return true
    }

    @Synchronized fun claimHost(): HostClaim {
        if (!managed) {
            // Headless reports retain the URL delivery service's bounded deduplication window.
            if (!reported) { reported = true; generation++ }
            return HostClaim(HostReport.UNMANAGED, generation, delivery)
        }
        val claim = claimSdk() ?: return HostClaim(HostReport.DUPLICATE, generation, delivery)
        return HostClaim(HostReport.FIRST, claim.ticket, claim.delivery)
    }

    @Synchronized fun release(ticket: Long) {
        if (generation == ticket) reported = false
    }

    /** Captured with the claim: resetting a placement cannot change an accepted delivery. */
    class UrlDelivery {
        private val deliveredUrls = mutableSetOf<String>()
        private val mutex = Mutex()

        suspend fun deliverUrls(urls: List<String>, send: suspend (String) -> Unit) = mutex.withLock {
            var failure: Throwable? = null
            for (url in urls.distinct()) {
                if (url in deliveredUrls) continue
                try {
                    send(url)
                    deliveredUrls += url
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = ReportPolicy.moreReportable(failure, error)
                }
            }
            failure?.let { throw it }
            Unit
        }
    }
}
