package ai.gravityfield.gravity_sdk.network

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.http.URLDecodeException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class EngagementTransport(private val client: HttpClient) {
    suspend fun send(url: String, apiKey: String? = null) {
        // Encodes characters such as `|`, `{` and spaces, which java.net.URI rejects.
        val target = requireNotNull(url.toHttpUrlOrNull()) { "Invalid engagement URL" }
        val status = client.get(target.toString()) {
            // A WRIMP or engagement 2xx does not wake the offline queue.
            attributes.put(NoQueueWake, Unit)
            if (apiKey != null) header("Authorization", "Bearer $apiKey")
        }.status.value
        if (status !in 200..299) throw EngagementHttpException(status)
    }

    companion object {
        fun isRetryable(error: Throwable): Boolean = when (error) {
            is EngagementHttpException -> error.status == 408 || error.status == 429 || error.status >= 500
            is IllegalArgumentException, is java.net.URISyntaxException, is URLDecodeException -> false
            else -> true
        }
    }
}
