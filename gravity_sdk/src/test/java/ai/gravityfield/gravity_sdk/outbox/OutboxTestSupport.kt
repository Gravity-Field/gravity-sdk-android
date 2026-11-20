package ai.gravityfield.gravity_sdk.outbox

/** In-memory queue store shared by outbox tests. */
internal class MemoryEventQueueStore(var entries: List<QueuedEvent> = emptyList()) : EventQueueStore {
    var failWrite = false
    var failRead = false
    var writes = 0
    override fun read(): List<QueuedEvent> { if (failRead) throw java.io.IOException("read"); return entries }
    override fun write(entries: List<QueuedEvent>) { if (failWrite) throw java.io.IOException("write"); writes++; this.entries = entries }
}

internal fun queued(body: String, createdAt: Long = 1_000L, attempts: Int = 0, firstFailure: Long? = null) =
    QueuedEvent(body = body, createdAtMillis = createdAt, attempts = attempts, firstServerFailureAtMillis = firstFailure)

internal fun ok(body: String = "{}") = EventDeliveryResponse(200, body)

internal fun status(code: Int, retryAfter: List<String> = emptyList()) = EventDeliveryResponse(code, "", retryAfter)
