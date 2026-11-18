package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders

/** Logs only request metadata; Ktor's raw logging includes bodies and exception text. */
internal val SafeHttpDiagnostics = createClientPlugin("SafeHttpDiagnostics") {
    onRequest { request, _ ->
        Logger.d("HTTP", "${request.method.value} ${ErrorReportSanitizer.sanitizeUrls(request.url.buildString())}")
        if (request.headers[HttpHeaders.Authorization] != null) {
            Logger.d("HTTP", "Authorization: [redacted]")
        }
    }
    onResponse { response ->
        val request = response.call.request
        Logger.d("HTTP", "${request.method.value} ${ErrorReportSanitizer.sanitizeUrls(request.url.toString())} ${response.status.value}")
    }
}
