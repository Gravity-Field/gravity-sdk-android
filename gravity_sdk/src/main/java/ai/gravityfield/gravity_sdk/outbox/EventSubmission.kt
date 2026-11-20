package ai.gravityfield.gravity_sdk.outbox

/** Captured before dispatch or waiting for session initialization; clear invalidates this token. */
internal data class EventSubmission(
    val queue: EventOutbox,
    val epoch: Long,
    val section: String,
) {
    fun isCurrent(): Boolean = queue.epoch == epoch
}

/**
 * An entry held for its online send. [unpersisted] is set when it is not on disk; [retryWrite]
 * when that is because the write failed, so a failed send writes it once more (row 20). A body
 * over [EventOutbox.MAX_PERSISTED_BODY_BYTES] is never written (row 12).
 */
internal data class EventReservation(
    val id: String, val epoch: Long, val durable: Boolean,
    val unpersisted: QueuedEvent? = null, val retryWrite: Boolean = false,
)

internal data class EventOwner(val token: String?, val process: String?, val version: Long)

internal class EventDeliveryContext(val submission: EventSubmission?) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<EventDeliveryContext>
}
