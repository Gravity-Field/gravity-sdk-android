package ai.gravityfield.gravity_sdk.outbox

import ai.gravityfield.gravity_sdk.utils.WallClock
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull

internal const val QUEUED_EVENT_SCHEMA = 1

/** A namespace's queue file (SHA-256 of API key + section) or its interrupted write. */
private val NAMESPACE_FILE = Regex("[a-f0-9]{64}\\.json(\\.tmp)?")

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

internal interface EventQueueStore {
    fun read(): List<QueuedEvent>
    fun write(entries: List<QueuedEvent>)

    /** Removes everything stored, entries kept for a newer schema included (`clearQueue`). */
    fun clear() = write(emptyList())

    /** Names of the files this store writes in its directory (`clearQueue` keeps them). */
    fun files(): Set<String> = emptySet()

    /** What the last [read] could not use, or null when nothing; taking empties it. */
    fun takeReadIssues(): StoreReadIssues? = null
}

/**
 * [lost] stored entries could not be decoded and are gone with the next write; [futureVersion]
 * entries belong to a newer schema and stay on disk for the SDK version that wrote them.
 */
internal data class StoreReadIssues(val lost: Int, val futureVersion: Int)

/** Only the outbox IO dispatcher accesses this SDK-private, no-backup file. */
internal class FileEventQueueStore(
    fileProvider: () -> File,
    private val maxAgeMillis: () -> Long = { 7 * 24 * 60 * 60 * 1000L },
    private val now: () -> Long = System::currentTimeMillis,
) : EventQueueStore {
    constructor(file: File) : this({ file })
    private val file by lazy(fileProvider)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Entries of a newer schema, kept as read and written back by every [write] but [clear]. */
    private var preserved = emptyList<JsonElement>()
    private var lost = 0
    private var futureVersion = 0

    /**
     * Decodes entry by entry: a damaged entry is skipped and counted as lost, an entry of a
     * newer schema is kept aside (see [preserved]), and a file that is not a JSON array counts
     * as one lost entry and is replaced by the next [write].
     */
    override fun read(): List<QueuedEvent> {
        lost = 0
        futureVersion = 0
        // Old API-key/section namespaces cannot be replayed by this instance. Retain
        // recent files for configuration switches, but delete them after delivery TTL.
        // An unset clock cannot age files; implausible stamps get a full TTL once it is set.
        runCatching {
            val currentTime = now()
            if (currentTime < WallClock.MIN_PLAUSIBLE_WALL_CLOCK) return@runCatching
            val own = files()
            file.parentFile?.listFiles()?.filter {
                it.name !in own && it.isFile && it.name.matches(NAMESPACE_FILE)
            }?.forEach {
                val modified = it.lastModified()
                if (modified < WallClock.MIN_PLAUSIBLE_WALL_CLOCK || modified > currentTime) {
                    it.setLastModified(currentTime)
                } else if (currentTime - modified >= maxAgeMillis()) {
                    it.delete()
                }
            }
        }

        // Only the atomically committed file is authoritative after a process restart.
        val abandoned = File(file.path + ".tmp")
        if (abandoned.exists()) check(abandoned.delete()) { "Cannot remove interrupted event queue write" }
        if (!file.exists()) { preserved = emptyList(); return emptyList() }
        val text = file.readText() // Read failures are not evidence of corrupt data.
        val array = try { json.parseToJsonElement(text) as? JsonArray } catch (_: SerializationException) { null }
        if (array == null) {
            preserved = emptyList()
            lost = 1
            return emptyList()
        }
        val future = mutableListOf<JsonElement>()
        val entries = array.mapNotNull { element ->
            if (element.isFutureSchema()) { future += element; return@mapNotNull null }
            try { json.decodeFromJsonElement<QueuedEvent>(element) }
            catch (_: SerializationException) { lost++; null }
            catch (_: IllegalArgumentException) { lost++; null }
        }
        preserved = future
        futureVersion = future.size
        return entries
    }

    override fun write(entries: List<QueuedEvent>) {
        val text = if (preserved.isEmpty()) json.encodeToString(entries)
            else JsonArray(entries.map { json.encodeToJsonElement(it) } + preserved).toString()
        commit(text)
    }

    override fun clear() {
        commit(json.encodeToString(emptyList<QueuedEvent>()))
        preserved = emptyList()
    }

    override fun files(): Set<String> = setOf(file.name, file.name + ".tmp")

    /**
     * Removes the queue files of every other namespace (API key + section) in this directory,
     * newer-schema entries and interrupted writes included (`clearQueue`, row 13). This file, its
     * own `.tmp` and the names in [keep] (queues open in this process, already cleared by
     * [EventOutbox.clear] and possibly writing now) stay. Other files are not touched. Throws when
     * the directory cannot be listed or a file could not be removed, so the caller is never told
     * the data is gone while it is not.
     */
    fun deleteOtherNamespaces(keep: Set<String> = emptySet()) {
        val directory = file.parentFile ?: return
        if (!directory.exists()) return
        val listed = directory.listFiles() ?: throw java.io.IOException("Cannot list the event queue directory")
        val own = files() + keep
        val failed = listed.filter { it.isFile && it.name !in own && it.name.matches(NAMESPACE_FILE) }
            .filter { !it.delete() && it.exists() }
        check(failed.isEmpty()) { "Cannot remove ${failed.size} event queue file(s)" }
    }

    override fun takeReadIssues(): StoreReadIssues? {
        val issues = StoreReadIssues(lost, futureVersion).takeIf { it.lost > 0 || it.futureVersion > 0 }
        lost = 0
        futureVersion = 0
        return issues
    }

    private fun commit(text: String) {
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temporary.renameTo(file)) { "Cannot commit event queue" }
    }

    private fun JsonElement.isFutureSchema(): Boolean =
        ((this as? JsonObject)?.get("v") as? JsonPrimitive)?.intOrNull?.let { it > QUEUED_EVENT_SCHEMA } == true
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
