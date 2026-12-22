package ai.gravityfield.gravity_sdk.ui

import android.view.View
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** False when a repeated initialize replaced this instance: the same placement loads again from the new one.
 * Without [mayReload] it ends as failed, so a host that initializes on every load cannot repeat it forever. */
internal suspend fun <T> GravitySDK.loadInlineContent(
    placementVersion: Long? = null,
    mayReload: Boolean = true,
    awaitActive: suspend () -> Unit = {},
    load: suspend (SessionManager.Request) -> T,
    loaded: (T) -> Unit,
    failed: (SessionManager.Request, Throwable) -> Unit,
): Boolean {
    fun currentPlacement() = inlineIsActive && (placementVersion == null || inlinePlacementVersion == placementVersion)
    suspend fun finished(): Boolean {
        if (GravitySDK.instance.let { it === this || it.inlinePlacementVersion != placementVersion }) return true
        if (mayReload) return false
        withContext(Dispatchers.Main) { failed(userIdentitySnapshot(), IllegalStateException("SDK replaced")) }
        return true
    }
    while (true) {
        currentCoroutineContext().ensureActive()
        awaitActive()
        if (!currentPlacement()) return finished()
        val identity = inlineUserIdentitySnapshot()
        val result = outlivingSignIn(identity) {
            try {
                Result.success(load(identity))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
        }
        val accepted = withContext(Dispatchers.Main) {
            if (!currentPlacement()) return@withContext null
            var applied = false
            withCurrentUser(identity, stale = {}) {
                val failure = result.exceptionOrNull() ?: try {
                    loaded(result.getOrThrow())
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    error
                }
                if (failure != null) {
                    try {
                        failed(identity, failure)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Failure cleanup is best-effort; do not crash the host or retry it.
                    }
                }
                applied = true
            }
            applied
        }
        if (accepted == null) return finished()
        if (accepted) return true
        // An old user's result (including an error) says nothing about the current user.
        // Retry without touching the loading state or any content already on screen.
    }
}

/** A sign-in replaces the placement, but the first anonymous answer still names this device: only its content is dropped. */
private suspend fun <T> GravitySDK.outlivingSignIn(identity: SessionManager.Request, load: suspend () -> T): T {
    val request = CoroutineScope(currentCoroutineContext() + SupervisorJob()).async { load() }
    try {
        return request.await()
    } finally {
        if (!stillNamesDevice(identity)) request.cancel()
    }
}

/** The height an inline load asked for: 0 without content, null when the campaign sets none. */
internal class InlineLoadedHeight(val dp: Double?, val isEmpty: Boolean)

/** Tells the host after the loaded state is applied and outside the SDK locks. */
internal suspend fun InlineRecreationEntry.notifyInlineLoaded(onLoaded: () -> Unit) = withContext(Dispatchers.Main) {
    if (!isCurrentIdentity()) return@withContext
    try {
        onLoaded()
    } catch (e: Exception) {
        Logger.e("Inline", "Host onLoaded callback failed", cause = e)
    }
}

/** Keep the original request on detach, but never issue a stale retry for a removed placement. */
internal suspend fun View.awaitInlineAttachment() = withContext(Dispatchers.Main.immediate) {
    if (isAttachedToWindow) return@withContext
    var listener: View.OnAttachStateChangeListener? = null
    try {
        suspendCancellableCoroutine<Unit> { continuation ->
            listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
                override fun onViewDetachedFromWindow(view: View) = Unit
            }
            addOnAttachStateChangeListener(listener)
        }
    } finally {
        listener?.let { removeOnAttachStateChangeListener(it) }
    }
}
