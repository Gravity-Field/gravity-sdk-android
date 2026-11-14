package ai.gravityfield.gravity_sdk.outbox

/** Captured before dispatch or waiting for session initialization; clear invalidates this token. */
internal data class EventSubmission(
    val queue: EventOutbox,
    val epoch: Long,
    val section: String,
    val url: String,
) {
    fun isCurrent(): Boolean = queue.epoch == epoch
}

internal data class EventReservation(val id: String, val epoch: Long, val durable: Boolean, val unpersisted: QueuedEvent? = null)

internal data class EventOwner(val token: String?, val process: String?, val version: Long)

internal class EventDeliveryContext(val submission: EventSubmission?) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<EventDeliveryContext>
}
