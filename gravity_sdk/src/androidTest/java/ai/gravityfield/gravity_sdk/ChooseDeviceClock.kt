package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.network.RequestBatcher
import kotlinx.coroutines.CoroutineScope

/** Freeze the existing batch timer while independent device/UI entrypoints register their requests. */
internal class ChooseDeviceClock(scope: CoroutineScope) : AutoCloseable {
    private val repository = GravityRepository.instance
    val batcher = repository.javaClass.getDeclaredField("chooseBatcher").apply { isAccessible = true }
        .get(repository) as RequestBatcher<*, *>
    private val field = batcher.javaClass.getDeclaredField("scope").apply { isAccessible = true }
    private val previous = field.get(batcher)
    init { field.set(batcher, scope) }
    override fun close() { batcher.invalidate { true }; field.set(batcher, previous) }
}
