package ai.gravityfield.gravity_sdk.outbox

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val QUEUED_EVENT_SCHEMA = 1

/**
 * A stored `/event` request. The destination is not stored: the queue namespace (API key +
 * section) fixes the environment, and the current `proxyUrl` is resolved at send time.
 * Legacy entries with a `url` field still decode; the field is ignored.
 */
@Serializable
internal data class QueuedEvent(
    val id: String = UUID.randomUUID().toString(),
    val body: String,
    val createdAtMillis: Long,
    val attempts: Int = 0,
    val firstServerFailureAtMillis: Long? = null,
    val identityLifetime: String? = null,
    val identityProcess: String? = null,
    val identityVersion: Long = 0,
    val finalAnonymous: Boolean = false,
    val v: Int = QUEUED_EVENT_SCHEMA,
)

internal class CorruptEventQueue : Exception("Unreadable event queue data")

internal interface EventQueueStore {
    fun read(): List<QueuedEvent>
    fun write(entries: List<QueuedEvent>)
}

/** Only the outbox IO dispatcher accesses this SDK-private, no-backup file. */
internal class FileEventQueueStore(
    fileProvider: () -> File,
    private val maxAgeMillis: () -> Long = { 7 * 24 * 60 * 60 * 1000L },
) : EventQueueStore {
    constructor(file: File) : this({ file })
    private val file by lazy(fileProvider)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun read(): List<QueuedEvent> {
        // Old API-key/section namespaces cannot be replayed by this instance. Retain
        // recent files for configuration switches, but delete them after delivery TTL.
        runCatching {
            val currentTime = System.currentTimeMillis()
            file.parentFile?.listFiles()?.filter {
                it != file && it.isFile && it.name.matches(Regex("[a-f0-9]{64}\\.json(\\.tmp)?")) &&
                    currentTime - it.lastModified() >= maxAgeMillis()
            }?.forEach { it.delete() }
        }

        // Only the atomically committed file is authoritative after a process restart.
        val abandoned = File(file.path + ".tmp")
        if (abandoned.exists()) check(abandoned.delete()) { "Cannot remove interrupted event queue write" }
        if (!file.exists()) return emptyList()
        val text = file.readText() // Read failures are not evidence of corrupt data.
        return try { json.decodeFromString(text) }
        catch (_: SerializationException) { throw CorruptEventQueue() }
    }

    override fun write(entries: List<QueuedEvent>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(json.encodeToString(entries).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temporary.renameTo(file)) { "Cannot commit event queue" }
    }
}

internal fun QueuedEvent.hasUserIdentity(): Boolean = runCatching {
    val body = kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
    val user = body?.get("user") as? kotlinx.serialization.json.JsonObject
    listOf("uid", "custom").any { key ->
        val value = user?.get(key) as? kotlinx.serialization.json.JsonPrimitive
        value != null && value !== kotlinx.serialization.json.JsonNull && value.content.isNotEmpty()
    }
}.getOrDefault(false)

/** Replaces only the user; event data and time remain the original snapshot. */
internal fun QueuedEvent.resolveUser(proposed: String, allowAnonymous: Boolean): QueuedEvent {
    if (body == proposed) return this
    val original = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? kotlinx.serialization.json.JsonObject ?: return this
    val candidate = runCatching { Json.parseToJsonElement(proposed) }.getOrNull() as? kotlinx.serialization.json.JsonObject ?: return this
    val old = original["user"] as? kotlinx.serialization.json.JsonObject ?: return this
    val user = candidate["user"] as? kotlinx.serialization.json.JsonObject ?: return this
    val sameOwner = listOf("uid", "custom").all { old[it] == user[it] }
    if (!sameOwner && !(allowAnonymous && !hasUserIdentity())) return this
    return copy(body = kotlinx.serialization.json.JsonObject(original + ("user" to user)).toString())
}
