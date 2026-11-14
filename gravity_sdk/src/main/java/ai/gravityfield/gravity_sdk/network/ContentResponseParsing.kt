package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.utils.Logger
import kotlinx.coroutines.CancellationException

/** Isolate parser failures at the smallest independently usable response unit. */
internal inline fun <T> parseResponseUnit(unit: String, parse: () -> T): T? {
    try {
        return parse()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Logger.w("ContentResponse", "Skipping malformed $unit")
        return null
    }
}
