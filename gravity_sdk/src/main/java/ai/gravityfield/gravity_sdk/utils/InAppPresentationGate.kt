package ai.gravityfield.gravity_sdk.utils

/** Bridges /choose to the WRIMP acknowledgement; server frequency caps remain authoritative. */
internal class InAppPresentationGate(
    private val acknowledgementTimeoutMillis: Long = 60_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val deliveryPending: (String) -> Boolean = { false },
) {
    data class Request(val sequence: Long, val generation: Long, val screen: Long, val route: Long = 0, val passive: Boolean = false)
    data class Reservation(val id: Long, val campaignId: String, val generation: Long, val screen: Long, val route: Long? = null)
    private data class Pending(
        val reservation: Reservation,
        val contentIds: MutableSet<String> = mutableSetOf(),
        var visible: Boolean = false,
        val attachments: MutableMap<String, Int> = mutableMapOf(),
        var acknowledged: Boolean = false,
        var deliveryId: String? = null,
        var expiresAt: Long? = null,
    ) {
        val attached get() = attachments.isNotEmpty()
    }

    private var sequence = 0L
    private var generation = 0L
    private var screen = 0L
    private var route = 0L
    private var location: String? = null
    private val pending = mutableMapOf<String, Pending>()
    private val confirmedThrough = mutableMapOf<String, Long>()

    @Synchronized
    fun <T> scoped(body: () -> T): T = body()

    @Synchronized
    fun beginRequest(location: String, newScreen: Boolean): Request {
        sequence++
        if (newScreen) route++
        if (newScreen || this.location != location) {
            screen++
            this.location = location
            pending.entries.removeAll { !it.value.attached && !it.value.visible && it.value.expiresAt == null && (newScreen || it.value.reservation.route == null) }
        }
        return Request(sequence, generation, screen, route)
    }

    @Synchronized
    fun sameScreen(request: Request) = request.route == route

    @Synchronized
    fun passiveRequest(): Request = Request(++sequence, generation, screen, route, passive = true)

    @Synchronized
    fun attached(contentId: String) {
        campaign(contentId)?.let { pending[it]?.apply {
            attachments[contentId] = (attachments[contentId] ?: 0) + 1
            expiresAt = null
        } }
    }

    @Synchronized
    fun detached(contentId: String, owner: Reservation? = null) {
        (owner?.campaignId ?: campaign(contentId))?.let { pending[it]?.apply {
            if (owner != null && reservation != owner) return@apply
            val count = attachments[contentId]
            if (count != null) {
                if (count <= 1) attachments.remove(contentId) else attachments[contentId] = count - 1
            }
            if (!attached) {
                if (!visible || acknowledged) pending.remove(it)
                else expiresAt = now() + VisibleImpressionStore.PROTECTION_MILLIS
            }
        } }
    }

    /** Prepared replacements retain the original campaign's presentation scope. */
    @Synchronized
    fun bind(originalContentId: String, replacementContentId: String) {
        campaign(originalContentId)?.let { pending[it]?.contentIds?.add(replacementContentId) }
    }

    @Synchronized
    fun isCurrent(request: Request) = request.generation == generation && (if (request.passive) request.route == route else request.screen == screen)

    @Synchronized
    fun reset() {
        generation++
        pending.clear()
        confirmedThrough.clear()
        location = null
    }

    @Synchronized
    fun reserve(campaignId: String, request: Request): Reservation? {
        val time = now()
        pending.entries.removeAll { !it.value.attached && it.value.expiresAt?.let { expiry -> expiry <= time } == true }
        if (!isCurrent(request) || pending.containsKey(campaignId) || deliveryPending(campaignId) ||
            request.sequence <= (confirmedThrough[campaignId] ?: 0L)) return null
        val reservation = Reservation(++sequence, campaignId, generation, screen, if (request.passive) request.route else null)
        pending[campaignId] = Pending(reservation)
        return reservation
    }

    @Synchronized
    fun owns(reservation: Reservation): Boolean {
        val entry = pending[reservation.campaignId] ?: return false
        if (entry.reservation != reservation || reservation.generation != generation) return false
        if (reservation.route?.let { it != route } ?: (reservation.screen != screen)) return false
        return entry.attached || entry.expiresAt?.let { it > now() } != false
    }
    @Synchronized
    fun retains(reservation:Reservation):Boolean {
        val entry=pending[reservation.campaignId] ?: return false
        return entry.reservation==reservation && reservation.generation==generation &&
            (entry.attached || entry.expiresAt?.let { it>now() }!=false)
    }

    /** Called on the UI thread so scope validation and presentation cannot interleave. */
    @Synchronized
    fun present(reservation: Reservation, contentIds: List<String>, show: () -> Boolean): Boolean {
        val entry = pending[reservation.campaignId] ?: return false
        if (reservation.generation != generation || (if (reservation.route != null) reservation.route != route else reservation.screen != screen) ||
            entry.reservation != reservation) return false
        entry.contentIds.addAll(contentIds)
        entry.expiresAt = now() + acknowledgementTimeoutMillis
        var shown = false
        try {
            shown = show()
            return shown
        } finally {
            if (!shown) cancel(reservation)
        }
    }

    @Synchronized
    fun cancel(reservation: Reservation) {
        if (pending[reservation.campaignId]?.reservation == reservation) pending.remove(reservation.campaignId)
    }

    @Synchronized
    fun queued(reservation:Reservation) {
        pending[reservation.campaignId]?.takeIf { it.reservation==reservation }?.expiresAt=null
    }

    @Synchronized
    fun visible(contentId: String) {
        campaign(contentId)?.let {
            pending[it]?.visible = true
        }
    }

    @Synchronized
    fun visibleDurable(contentId: String, deliveryId: String? = null) {
        campaign(contentId)?.let { pending[it]?.apply {
            visible = true
            this.deliveryId = deliveryId
            expiresAt = now() + VisibleImpressionStore.PROTECTION_MILLIS
        } }
    }

    /** A discarded/expired event is not a server acknowledgement. */
    @Synchronized
    fun deliveryAbandoned(contentId: String, deliveryId: String? = null) {
        campaign(contentId)?.let {
            val entry = pending[it]
            if (deliveryId == null || entry?.deliveryId == deliveryId) {
                if (entry?.attached == true) { entry.visible = false; entry.deliveryId = null }
                else pending.remove(it)
            }
        }
    }

    @Synchronized
    fun closed(contentId: String) {
        campaign(contentId)?.let { if (pending[it]?.visible == false && pending[it]?.attached == false) pending.remove(it) }
    }

    @Synchronized
    fun finishDelivery(campaignId: String, contentId: String, acknowledged: Boolean, deliveryId: String? = null, remove: () -> Boolean) {
        if (!remove()) return // Already expired/evicted; a late response cannot release a newer owner.
        if (acknowledged) acknowledgedCampaign(campaignId, deliveryId) else deliveryAbandoned(contentId, deliveryId)
    }

    @Synchronized
    fun acknowledged(contentId: String) {
        val campaignId = campaign(contentId) ?: return
        acknowledgedCampaign(campaignId)
    }

    @Synchronized
    fun acknowledgedCampaign(campaignId: String, deliveryId: String? = null) {
        // Also covers restored queue entries, which have no in-memory UI reservation.
        confirmedThrough[campaignId] = sequence
        // A 1–7 day old response must not release a newer opening after protection expired.
        val entry = pending[campaignId]
        if (deliveryId == null || entry?.deliveryId == deliveryId) {
            if (entry?.attached == true) entry.acknowledged = true else pending.remove(campaignId)
        }
        if (confirmedThrough.size > 512) {
            confirmedThrough.minByOrNull { it.value }?.key?.let { confirmedThrough.remove(it) }
        }
    }

    @Synchronized
    fun campaignId(contentId: String): String? = campaign(contentId)

    private fun campaign(contentId: String) = pending.entries.firstOrNull {
        contentId in it.value.contentIds
    }?.key
}
