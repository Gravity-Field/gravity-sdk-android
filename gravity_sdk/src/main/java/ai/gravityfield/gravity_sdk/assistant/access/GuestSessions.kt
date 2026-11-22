package ai.gravityfield.gravity_sdk.assistant.access

import ai.gravityfield.gravity_sdk.network.AssistantApiResult
import ai.gravityfield.gravity_sdk.network.GuestSession
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/**
 * Guest tokens per section and uid. Concurrent callers for the same pair share one registration,
 * which keeps running when a caller gives up waiting.
 */
internal class GuestSessions(
    private val api: ShoppingApi,
    private val storage: GuestSessionStorage,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
) {

    private val lock = Any()
    private val registrations = mutableMapOf<String, Deferred<AssistantApiResult<GuestSession>>>()

    suspend fun token(section: String, uid: String): AssistantApiResult<String> {
        val key = key(section, uid)
        withContext(Dispatchers.IO) { storage.read(key) }?.let {
            return AssistantApiResult.Success(it.accessToken)
        }

        val registration = synchronized(lock) {
            registrations[key] ?: scope.async(start = CoroutineStart.LAZY) {
                register(key, section, uid)
            }.also { deferred ->
                registrations[key] = deferred
                deferred.invokeOnCompletion {
                    synchronized(lock) {
                        if (registrations[key] === deferred) registrations.remove(key)
                    }
                }
            }
        }
        registration.start()

        return when (val result = registration.await()) {
            is AssistantApiResult.Success -> AssistantApiResult.Success(result.value.accessToken)
            is AssistantApiResult.Failure -> result
        }
    }

    /** Id of the stored session, or null if there is none. */
    suspend fun sessionId(section: String, uid: String): String? {
        return withContext(Dispatchers.IO) { storage.read(key(section, uid)) }?.sessionId
    }

    /** Drops the session rejected by the service; a newer session of the same pair is kept. */
    suspend fun drop(section: String, uid: String, rejectedToken: String) {
        withContext(Dispatchers.IO) { storage.remove(key(section, uid), rejectedToken) }
    }

    /**
     * Registers a guest unless a session was stored after the caller's read: a registration
     * finished in between is no longer shared, but its session is already in [storage].
     */
    private suspend fun register(key: String, section: String, uid: String): AssistantApiResult<GuestSession> {
        storage.read(key)?.let { return AssistantApiResult.Success(it) }
        val result = api.registerGuest(tenantId = section, resourceId = uid)
        if (result is AssistantApiResult.Success) storage.write(key, result.value)
        return result
    }

    private fun key(section: String, uid: String) = "$section\u0000$uid"
}
