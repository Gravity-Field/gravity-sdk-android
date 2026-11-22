package ai.gravityfield.gravity_sdk.assistant

import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessManager
import ai.gravityfield.gravity_sdk.assistant.access.AssistantAccessOwner
import ai.gravityfield.gravity_sdk.assistant.access.AuthorizedResult
import ai.gravityfield.gravity_sdk.assistant.access.ResumeBinding
import ai.gravityfield.gravity_sdk.assistant.access.ResumeBindingStorage
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.ShoppingHistory
import ai.gravityfield.gravity_sdk.network.AssistantApiFailure
import ai.gravityfield.gravity_sdk.network.ShoppingApi
import ai.gravityfield.gravity_sdk.network.ShoppingHistoryRequest
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Outcome of loading a dialog from history. */
internal sealed interface HistoryLoadResult {

    data class Loaded(val history: ShoppingHistory) : HistoryLoadResult

    /** The thread has no messages yet; it can still be continued. */
    data object Empty : HistoryLoadResult

    /** The thread or, with [sessionExpired], its guest session is gone; the binding was removed. */
    data class NotFound(val sessionExpired: Boolean = false) : HistoryLoadResult

    /** Temporary failure; the thread can be loaded again. */
    data class Failed(val failure: AssistantApiFailure) : HistoryLoadResult
}

/** Keeps the dialog to resume after a restart, per section, uid and access mode, and loads its history. */
internal class AssistantResumer(
    private val api: ShoppingApi,
    private val access: AssistantAccessManager,
    private val bindings: ResumeBindingStorage,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    companion object {
        private const val TAG = "AssistantResume"
        private const val HTTP_NOT_FOUND = 404
        private const val BACKWARD = "backward"
    }

    /** Applies binding operations one at a time in call order, so a late write cannot undo a newer change. */
    private val lock = Mutex()

    /** The binding of [owner] if it has not expired and belongs to the current guest session; otherwise it is removed. */
    suspend fun binding(owner: AssistantAccessOwner, ttlMillis: Long): ResumeBinding? = lock.withLock {
        val key = key(owner)
        val binding = withContext(Dispatchers.IO) { bindings.read(key) } ?: return null

        val expired = clock() - binding.updatedAtMillis > ttlMillis
        val otherSession = binding.sessionId != access.guestSessionId(owner)
        if (!expired && !otherSession) return binding

        Logger.i(TAG, if (expired) "Dialog to resume has expired" else "Dialog to resume belongs to another session")
        withContext(Dispatchers.IO) { bindings.remove(key) }
        null
    }

    suspend fun save(owner: AssistantAccessOwner, threadId: String) = lock.withLock {
        val binding = ResumeBinding(
            threadId = threadId,
            updatedAtMillis = clock(),
            sessionId = access.guestSessionId(owner),
        )
        withContext(Dispatchers.IO) { bindings.write(key(owner), binding) }
    }

    suspend fun clear(owner: AssistantAccessOwner) = lock.withLock {
        withContext(Dispatchers.IO) { bindings.remove(key(owner)) }
    }

    /** Loads the last [limit] messages of [threadId]; a missing thread or an expired guest session removes the binding. */
    suspend fun load(owner: AssistantAccessOwner, threadId: String, limit: Int): HistoryLoadResult {
        val request = ShoppingHistoryRequest(
            tenantId = owner.section,
            resourceId = owner.uid,
            threadId = threadId,
            paginationMode = BACKWARD,
            limit = limit,
        )

        return when (val result = access.execute(owner) { api.history(request, it) }) {
            is AuthorizedResult.Success -> {
                if (result.value.items.isEmpty()) HistoryLoadResult.Empty else HistoryLoadResult.Loaded(result.value)
            }

            is AuthorizedResult.Failure -> {
                if (result.guestSessionExpired || result.failure.status == HTTP_NOT_FOUND) {
                    Logger.i(TAG, "Dialog is no longer available")
                    clear(owner)
                    HistoryLoadResult.NotFound(sessionExpired = result.guestSessionExpired)
                } else {
                    HistoryLoadResult.Failed(result.failure)
                }
            }
        }
    }

    private fun key(owner: AssistantAccessOwner): String {
        val mode = when (owner.access) {
            AssistantAccess.Guest -> "guest"
            is AssistantAccess.Client -> "client"
        }
        return "${owner.section}\u0000${owner.uid}\u0000$mode"
    }
}
