package ai.gravityfield.gravity_sdk.network

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.models.Device
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.GravityDataResponse
import ai.gravityfield.gravity_sdk.models.internal.LogMessage
import ai.gravityfield.gravity_sdk.models.internal.LogMessageLevel
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.TriggerEvent
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.models.encodeEvents
import ai.gravityfield.gravity_sdk.prefs.Prefs
import ai.gravityfield.gravity_sdk.utils.DeviceUtils
import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.utils.Logger
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
import io.ktor.http.HttpHeaders
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.json.JSONArray
import org.json.JSONObject
import ai.gravityfield.gravity_sdk.outbox.EventDeliveryContext
import kotlin.coroutines.coroutineContext
import ai.gravityfield.gravity_sdk.outbox.EventOwner
import ai.gravityfield.gravity_sdk.outbox.hasUserIdentity
import ai.gravityfield.gravity_sdk.outbox.EventReservation
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.outbox.QueuedEvent
import ai.gravityfield.gravity_sdk.outbox.EventDeliveryResponse
import ai.gravityfield.gravity_sdk.outbox.QueueReport
import ai.gravityfield.gravity_sdk.outbox.StorageOperation
import io.ktor.http.content.TextContent
import io.ktor.util.AttributeKey
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val BASE_URL = "https://evs-01.gravityfield.ai/v2"
internal const val CHOOSE = "/choose"
private const val VISIT = "/visit"
private const val EVENT = "/event"
private const val EVENT_QUEUE = "EventQueue"

/**
 * Marks a request whose 2xx does not wake the offline queue: the queue's own deferred `/event`
 * and WRIMP/engagement requests. Otherwise each delivery from the queue would start another pass
 * (one send per pass in the background, unpaced). Online `/visit`, `/choose` and `/event` wake it.
 */
internal val NoQueueWake = AttributeKey<Unit>("NoQueueWake")

internal class GravityRepository(
    private val sessions: SessionManager = sessionManager,
    suppliedClient: HttpClient? = null,
    private val section: () -> String = { GravitySDK.instance.section },
    private val device: () -> Device = { DeviceUtils.getDevice() },
    // Request options stay in the request snapshot; the current route is intentionally read at send time.
    private val endpoint: () -> String = { val config = SdkConfiguration.snapshot; config.proxyUrl ?: BASE_URL },
    private val suppliedErrorClient: HttpClient? = null,
    private val errorReportLimiter: ErrorReportLimiter = ErrorReportLimiter(),
    private val errorEndpoint: () -> String = { "https://sdk-sentry.gravityfield.ai/error" },
    private val chooseScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val apiKey: () -> String = { GravitySDK.instance.apiKey },
    private val contextAttributes: () -> Map<String, String> = { DeviceUtils.contextAttributes },
) {

    companion object {
        val sessionManager = SessionManager(Prefs) { reportUidStorageFailure(it) }.apply {
            onEventLifetimeFailure = { Logger.e(TAG, "Event identity lifetime unavailable: ${it.javaClass.simpleName}", sendToBack = false) }
        }
        private val _instance by lazy { GravityRepository() }

        /** A disk failure: an IOException here is not a network failure, so it is not the cause. */
        internal fun reportUidStorageFailure(error: Exception) {
            Logger.e(TAG, "Cannot persist server UID: ${error.javaClass.simpleName}", error, cause = null)
        }

        val instance: GravityRepository
            get() = _instance

        private const val TAG = "Repository"

        private fun createAuthInterceptor() = createClientPlugin("AuthInterceptor") {
            onRequest { request, _ ->
                if (!request.headers.contains("Authorization")) {
                    request.header("Authorization", "Bearer ${GravitySDK.instance.apiKey}")
                }
            }
        }

        private fun createHttpClient(json: Json, auth: Boolean): HttpClient {
            return HttpClient(OkHttp) {
                engine {
                    config {
                        connectTimeout(5_000, TimeUnit.MILLISECONDS)
                        readTimeout(5_000, TimeUnit.MILLISECONDS)
                        writeTimeout(5_000, TimeUnit.MILLISECONDS)
                        // A whole-call deadline interrupts progress in headers and body too.
                        callTimeout(5_000, TimeUnit.MILLISECONDS)
                        dispatcher(okhttp3.Dispatcher().apply {
                            maxRequests = 64
                            maxRequestsPerHost = 64
                        })
                        // Reuse connections, retiring idle sockets before the backend's keep-alive limit.
                        connectionPool(okhttp3.ConnectionPool(5, 30, TimeUnit.SECONDS))
                        // HTTP/1.1 timeouts retire the socket after a silent network drop.
                        protocols(listOf(okhttp3.Protocol.HTTP_1_1))
                        addInterceptor { chain ->
                            val request = chain.request()
                            val body = request.body
                            val oneShot = if (request.method == "POST" && body != null) {
                                request.newBuilder().method(request.method, object : okhttp3.RequestBody() {
                                    override fun contentType() = body.contentType()
                                    override fun contentLength() = body.contentLength()
                                    override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
                                    override fun isOneShot() = true
                                }).build()
                            } else request
                            chain.proceed(oneShot)
                        }
                    }
                }
                defaultRequest {
                    contentType(ContentType.Application.Json)
                }

                install(ContentNegotiation) {
                    json(json = json)
                }

                if (auth) {
                    install(createAuthInterceptor())
                    install(createClientPlugin("EventQueueWake") {
                        onResponse { response ->
                            if (response.status.value in 200..299 &&
                                !response.call.request.attributes.contains(NoQueueWake))
                                GravitySDK.initializedInstanceOrNull?.wakeEventQueue()
                        }
                    })
                }

                install(HttpTimeout) {
                    connectTimeoutMillis = 5000
                    requestTimeoutMillis = 5000
                    socketTimeoutMillis = 5000
                }

                // Log only request metadata; Ktor's raw logging includes bodies and exception text.
                install(createClientPlugin("SafeHttpDiagnostics") {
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
                })
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        encodeDefaults = true
        classDiscriminatorMode = ClassDiscriminatorMode.NONE
    }

    private val usesSdkEventQueue = suppliedClient == null && sessions === sessionManager
    private val client = suppliedClient ?: createHttpClient(json, auth = true)
    private val errorReportingClient by lazy { suppliedErrorClient ?: createHttpClient(json, auth = false) }

    private val baseUrl: String
        get() = endpoint()

    internal data class VisitConfiguration(val section: String, val apiKey: String, val endpoint: String)

    internal fun visitConfiguration(section: String = this.section(), apiKey: String = this.apiKey()) =
        VisitConfiguration(section, apiKey, endpoint())

    suspend fun visit(
        pageContext: PageContext,
        options: Options,
        identity: SessionManager.Request,
        configuration: VisitConfiguration = visitConfiguration(),
    ): CampaignIdsResponse? {
        return try {
            sessions.execute(identity, { it.user }, deliverAlways = true) { requestUser ->
                val jsonBody = buildJsonObject {
                    put("sec", json.encodeToJsonElement(configuration.section))
                    put("device", json.encodeToJsonElement(device()))
                    put("type", json.encodeToJsonElement("screenview"))
                    put("user", json.encodeToJsonElement(requestUser))
                    put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                    put("options", json.encodeToJsonElement(options))
                }

                val data = client.post("${configuration.endpoint}$VISIT") {
                    header(HttpHeaders.Authorization, "Bearer ${configuration.apiKey}")
                    expectSuccess = true
                    setBody(jsonBody.toString())
                }.body<String>()

                parseCampaignIdsResponse(data)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            Logger.e(TAG, httpFailure(e), cause = e)
            null
        } catch (e: Exception) {
            // Parser exceptions can contain response bodies and credentials.
            Logger.e(TAG, "visit failed: ${e.javaClass.simpleName}", cause = e)
            null
        }
    }

    suspend fun event(
        events: List<TriggerEvent>,
        raisedAt: Date,
        pageContext: PageContext,
        options: Options,
        identity: SessionManager.Request,
    ): CampaignIdsResponse? {
        val captured = coroutineContext[EventDeliveryContext]
        val eventDelivery = if (captured != null) captured.submission else prepareEventDelivery()
        if (eventDelivery != null) return eventWithQueue(events, raisedAt, pageContext, options, identity, eventDelivery)
        val capturedSection = section()
        val capturedKey = apiKey()
        return try {
            sessions.execute(identity, { it.user }, deliverAlways = true) { requestUser ->
                val jsonBody = buildJsonObject {
                    put("sec", json.encodeToJsonElement(capturedSection))
                    put("device", json.encodeToJsonElement(device()))
                    put("data", encodeEvents(json, events, raisedAt))
                    put("user", json.encodeToJsonElement(requestUser))
                    put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                    put("options", json.encodeToJsonElement(options))
                }

                val data = client.post("$baseUrl$EVENT") {
                    header(HttpHeaders.Authorization, "Bearer $capturedKey")
                    expectSuccess = true
                    setBody(jsonBody)
                }.body<String>()

                readEventAnswer(data)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            Logger.e(TAG, httpFailure(e), cause = e)
            null
        } catch (e: Exception) {
            // Parser exceptions can contain response bodies and credentials.
            Logger.e(TAG, "event failed: ${e.javaClass.simpleName}", cause = e)
            null
        }
    }

    private val chooseConfiguration = AtomicLong()
    private val chooseReplacements = AtomicInteger()
    private val replacingChooseInstance: Boolean get() = chooseReplacements.get() != 0
    private val chooseBatcher = RequestBatcher<ChooseRequest, ContentResponse?>(
        chooseScope, { it.dedupKey }, { it.groupKey },
        isValid = { !replacingChooseInstance && it.configuration == chooseConfiguration.get() &&
            (!it.presentation || sessions.isCurrent(it.identity)) && (!it.anchor || !GravitySDK.instance.presentationLocked) },
        execute = ::executeChooseGroup,
    )

    internal fun invalidateChoosePresentation() = chooseBatcher.invalidate { it.presentation }
    internal fun deferPendingAnchors() = chooseBatcher.invalidate(includeInFlight = false) { it.anchor }

    /** Session gates can resume inline; keep choose admission closed until the new SDK is published. */
    internal fun beginChooseInstanceReplacement() {
        chooseReplacements.incrementAndGet()
        chooseConfiguration.incrementAndGet()
    }

    internal fun completeChooseInstanceReplacement() {
        chooseConfiguration.incrementAndGet()
        if (chooseReplacements.decrementAndGet() == 0) {
            chooseBatcher.invalidate(includeInFlight = false) { it.configuration != chooseConfiguration.get() }
        }
    }

    internal fun invalidateChooseInstance() {
        chooseConfiguration.incrementAndGet()
        chooseBatcher.invalidate(includeInFlight = false) { true }
    }

    suspend fun chooseBySelector(
        selector: String, options: Options, contentSettings: ContentSettings,
        identity: SessionManager.Request = sessions.snapshot(), pageContext: PageContext,
        rules: List<RtRule>? = null, presentation: Boolean = false, anchor: Boolean = false,
    ): ContentResponse? = chooseBatched(ChooseIdentifier("selector", selector), options, contentSettings, identity, pageContext, rules, presentation, anchor)

    suspend fun chooseByCampaignId(
        campaignId: String, options: Options, contentSettings: ContentSettings,
        identity: SessionManager.Request = sessions.snapshot(), pageContext: PageContext,
        rules: List<RtRule>? = null, presentation: Boolean = false,
    ): ContentResponse? = chooseBatched(ChooseIdentifier("campaignId", campaignId), options, contentSettings, identity, pageContext, rules, presentation)

    private suspend fun chooseBatched(
        identifier: ChooseIdentifier, options: Options, contentSettings: ContentSettings,
        identity: SessionManager.Request, pageContext: PageContext, rules: List<RtRule>?, presentation: Boolean, anchor: Boolean = false,
    ): ContentResponse? {
        return try {
            val configuration = chooseConfiguration.get()
            val item = buildJsonObject {
                put(identifier.field, JsonPrimitive(identifier.value))
                put("option", json.encodeToJsonElement(contentSettings))
                rules?.let { put("rules", json.encodeToJsonElement(it)) }
            }
            fun User.frozen() = copy(attributes = attributes?.toMap())
            val frozenIdentity = identity.copy(customUser = identity.customUser?.frozen(), knownUser = identity.knownUser?.frozen())
            val request = ChooseRequest(identifier, item,
                json.encodeToJsonElement(mixPageContextAttributes(pageContext)),
                json.encodeToJsonElement(options),
                json.encodeToJsonElement(frozenIdentity.customUser ?: frozenIdentity.knownUser),
                frozenIdentity, configuration, section(), apiKey(), json.encodeToJsonElement(device()), presentation, anchor)
            if (replacingChooseInstance || configuration != chooseConfiguration.get() || (presentation && !sessions.isCurrent(identity))) return null
            chooseBatcher.schedule(request)
        } catch (error: CancellationException) { throw error }
        catch (_: RequestBatcher.Invalidated) { null }
        catch (error: Exception) {
            Logger.e(TAG, "choose failed: ${error.javaClass.simpleName}", cause = error)
            null
        }
    }

    private suspend fun executeChooseGroup(requests: List<ChooseRequest>): List<ContentResponse?> {
        return try {
            coroutineScope {
                val results = java.util.IdentityHashMap<ChooseRequest, ContentResponse?>()
                val identity = requests.maxBy { it.identity.generation }.identity
                suspend fun runWave(wave: List<ChooseRequest>) {
                    val answers = executeChooseWave(wave, identity)
                    synchronized(results) { wave.zip(answers).forEach { (request, response) -> results[request] = response } }
                }
                val waves = chooseWaves(requests) { it.identifier }
                // A cold first wave establishes identity before any later same-group wave starts.
                val cold = requests.first().identity.let { it.customUser == null && it.knownUser?.ses == null }
                if (cold) runWave(waves.first())
                waves.drop(if (cold) 1 else 0).map { wave -> async { runWave(wave) } }.awaitAll()
                requests.map { results[it] }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: ResponseException) {
            logChooseFailure(error, requests.map { "${it.identifier.field} ${it.identifier.value}" }.distinct().joinToString())
            requests.map { null }
        }
        catch (error: Exception) {
            Logger.e(TAG, "choose failed: ${error.javaClass.simpleName}", cause = error)
            requests.map { null }
        }
    }

    private suspend fun executeChooseWave(wave: List<ChooseRequest>, identity: SessionManager.Request): List<ContentResponse?> {
        val captured = wave.first()
        if (replacingChooseInstance || captured.configuration != chooseConfiguration.get()) return wave.map { null }
        val response = sessions.execute(identity, { it.user }, deliverSnapshot = true) { requestUser ->
            if (replacingChooseInstance || captured.configuration != chooseConfiguration.get()) return@execute null
            val body = buildJsonObject {
                put("sec", JsonPrimitive(captured.section))
                put("data", JsonArray(wave.map { it.item }))
                put("device", captured.device)
                put("user", json.encodeToJsonElement(requestUser))
                put("ctx", captured.context)
                put("options", captured.options)
            }
            // The route is read when the batch is sent, like every other request.
            val text = client.post("$baseUrl$CHOOSE") {
                expectSuccess = true
                header(HttpHeaders.Authorization, "Bearer ${captured.apiKey}")
                setBody(body)
            }.body<String>()
            currentCoroutineContext().ensureActive()
            parseChooseBatchResponse(text)
        } ?: return wave.map { null }
        // An already sent initializer may establish identity, while its old content stays private.
        if (replacingChooseInstance || captured.configuration != chooseConfiguration.get()) return wave.map { null }
        return demuxChoose(response, wave.map { it.identifier })
    }

    suspend fun chooseByCampaignIdWithDetails(
        campaignId: String,
        options: Options,
        contentSettings: ContentSettings,
        identity: SessionManager.Request = sessions.snapshot(),
        pageContext: PageContext,
        rules: List<RtRule>? = null,
    ): GravityDataResponse<ContentResponse>? {
        val configuration = chooseConfiguration.get()
        val capturedSection = section()
        val capturedKey = apiKey()
        return try {
            sessions.execute(identity, { it.data.user }, sendSnapshot = true) { requestUser ->
                if (replacingChooseInstance || configuration != chooseConfiguration.get()) return@execute null
                val data = buildJsonObject {
                    put("campaignId", json.encodeToJsonElement(campaignId))
                    put("option", json.encodeToJsonElement(contentSettings))
                    rules?.let { put("rules", json.encodeToJsonElement(it)) }
                }
                val jsonBody = buildJsonObject {
                    put("sec", json.encodeToJsonElement(capturedSection))
                    put("data", JsonArray(listOf(data)))
                    put("device", json.encodeToJsonElement(device()))
                    put("user", json.encodeToJsonElement(requestUser))
                    put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                    put("options", json.encodeToJsonElement(options))
                }

                val stringData = client.post("$baseUrl$CHOOSE") {
                    expectSuccess = true
                    header(HttpHeaders.Authorization, "Bearer $capturedKey")
                    setBody(jsonBody)
                }.body<String>()

                parseContentResponse(stringData)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            logChooseFailure(e, "campaignId $campaignId")
            null
        } catch (e: Exception) {
            // Parser exceptions can contain response bodies and credentials.
            Logger.e(TAG, "chooseByCampaignIdWithDetails failed: ${e.javaClass.simpleName}", cause = e)
            null
        }
    }

    suspend fun chooseBySelectorWithDetails(
        selector: String,
        options: Options,
        contentSettings: ContentSettings,
        identity: SessionManager.Request = sessions.snapshot(),
        pageContext: PageContext,
        rules: List<RtRule>? = null,
    ): GravityDataResponse<ContentResponse>? {
        val configuration = chooseConfiguration.get()
        val capturedSection = section()
        val capturedKey = apiKey()
        return try {
            sessions.execute(identity, { it.data.user }, sendSnapshot = true) { requestUser ->
                if (replacingChooseInstance || configuration != chooseConfiguration.get()) return@execute null
                val data = buildJsonObject {
                    put("selector", json.encodeToJsonElement(selector))
                    put("option", json.encodeToJsonElement(contentSettings))
                    rules?.let { put("rules", json.encodeToJsonElement(it)) }
                }
                val jsonBody = buildJsonObject {
                    put("sec", json.encodeToJsonElement(capturedSection))
                    put("data", JsonArray(listOf(data)))
                    put("device", json.encodeToJsonElement(device()))
                    put("user", json.encodeToJsonElement(requestUser))
                    put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                    put("options", json.encodeToJsonElement(options))
                }

                val stringData = client.post("$baseUrl$CHOOSE") {
                    expectSuccess = true
                    header(HttpHeaders.Authorization, "Bearer $capturedKey")
                    setBody(jsonBody)
                }.body<String>()

                parseContentResponse(stringData)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            logChooseFailure(e, "selector $selector")
            null
        } catch (e: Exception) {
            // Parser exceptions can contain response bodies and credentials.
            Logger.e(TAG, "chooseBySelectorWithDetails failed: ${e.javaClass.simpleName}", cause = e)
            null
        }
    }

    suspend fun chooseByGroup(
        group: String,
        options: Options,
        contentSettings: ContentSettings,
        identity: SessionManager.Request = sessions.snapshot(),
        pageContext: PageContext,
        rules: List<RtRule>? = null,
    ): ContentResponse? {
        val configuration = chooseConfiguration.get()
        val capturedSection = section()
        val capturedKey = apiKey()
        return try {
            sessions.execute(identity, { it.data.user }, sendSnapshot = true) { requestUser ->
                if (replacingChooseInstance || configuration != chooseConfiguration.get()) return@execute null
                val data = buildJsonObject {
                    put("group", json.encodeToJsonElement(group))
                    put("option", json.encodeToJsonElement(contentSettings))
                    rules?.let { put("rules", json.encodeToJsonElement(it)) }
                }
                val jsonBody = buildJsonObject {
                    put("sec", json.encodeToJsonElement(capturedSection))
                    put("data", JsonArray(listOf(data)))
                    put("device", json.encodeToJsonElement(device()))
                    put("user", json.encodeToJsonElement(requestUser))
                    put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                    put("options", json.encodeToJsonElement(options))
                }

                val stringData = client.post("$baseUrl$CHOOSE") {
                    expectSuccess = true
                    header(HttpHeaders.Authorization, "Bearer $capturedKey")
                    setBody(jsonBody)
                }.body<String>()

                parseContentResponse(stringData)
            }?.data
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            logChooseFailure(e, "group $group")
            null
        } catch (e: Exception) {
            // Parser exceptions can contain response bodies and credentials.
            Logger.e(TAG, "chooseByGroup failed: ${e.javaClass.simpleName}", cause = e)
            null
        }
    }

    private fun logChooseFailure(error: ResponseException, selection: String) {
        if (error.response.status.value == 404) {
            Logger.i(TAG, "No campaign for $selection (HTTP 404)")
        } else {
            Logger.e(TAG, httpFailure(error), cause = error)
        }
    }

    private fun httpFailure(error: ResponseException): String {
        val request = error.response.call.request
        val path = when {
            request.url.encodedPath.endsWith(CHOOSE) -> CHOOSE
            request.url.encodedPath.endsWith(VISIT) -> VISIT
            request.url.encodedPath.endsWith(EVENT) -> EVENT
            else -> "/request"
        }
        return "${request.method.value} failed: HTTP ${error.response.status.value} $path"
    }

    internal suspend fun trackEngagementEvent(urls: List<String>, apiKey: String? = null, retry: Boolean = true) {
        val capturedKey = apiKey ?: this.apiKey()
        val capturedUrls = urls.toList()
        var failure: Exception? = null
        for (url in capturedUrls) {
            try {
                val send: suspend () -> Unit = { EngagementTransport(client).send(url, capturedKey) }
                if (retry) EngagementRequestRetry().send(send) else send()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A server failure of one URL is not hidden behind a network failure of another.
                failure = ReportPolicy.moreReportable(failure, error) as Exception
            }
        }
        failure?.let { throw it }
    }

    /**
     * Sends one diagnostic report to sdk-sentry, subject to [ErrorReportLimiter]: one report per
     * type per launch, ten attempts per minute. A network failure, cancellation, 3xx, 408, 429 or 5xx
     * releases the type for a later retry; any other 4xx keeps it taken.
     * A report skipped before transport because reporting was disabled releases its type,
     * but an attempt already admitted still counts toward the minute limit.
     */
    internal suspend fun sendErrorMessage(
        message: String,
        stacktrace: String,
        level: LogMessageLevel = LogMessageLevel.ERROR,
        extra: Map<String, String> = emptyMap(),
    ) {
        if (!SdkConfiguration.snapshot.errorReportingEnabled) return
        var permit: ErrorReportLimiter.Permit? = null
        var outcome = ReportOutcome.RETRYABLE
        try {
            currentCoroutineContext().ensureActive()
            val admitted = errorReportLimiter.begin(message, stacktrace) ?: return
            permit = admitted
            val current = sessions.reportingUser()
            val logMessage = LogMessage(
                message = admitted.message,
                level = level,
                sec = section(),
                uid = current.uid?.takeIf { it.isNotEmpty() } ?: device().id.orEmpty(),
                ses = current.ses ?: "no-session",
                sdkVersion = DeviceUtils.getSDKVersion(),
                platform = DeviceUtils.getPlatformVersion() ?: "",
                stacktrace = admitted.stacktrace,
                extra = extra.mapValues { ErrorReportSanitizer.sanitizeText(it.value, 1000) },
            )
            if (!SdkConfiguration.snapshot.errorReportingEnabled) return
            errorReportingClient.post(errorEndpoint()) {
                expectSuccess = true
                setBody(json.encodeToJsonElement(logMessage))
            }.body<String>()
            outcome = ReportOutcome.DELIVERED
        } catch (e: CancellationException) {
            throw e
        } catch (e: ResponseException) {
            outcome = reportOutcomeFor(e.response.status.value)
            Logger.e(TAG, "sendErrorMessage failed: ${e.javaClass.simpleName}", sendToBack = false)
        } catch (e: Exception) {
            Logger.e(TAG, "sendErrorMessage failed: ${e.javaClass.simpleName}", sendToBack = false)
        } finally {
            permit?.let { errorReportLimiter.complete(it, outcome) }
        }
    }

    /** sdk-sentry refuses a 4xx (other than 408/429) again on retry, so the type stays taken. */
    private fun reportOutcomeFor(status: Int): ReportOutcome = when (status) {
        408, 429 -> ReportOutcome.RETRYABLE
        in 400..499 -> ReportOutcome.FINAL
        else -> ReportOutcome.RETRYABLE
    }

    internal fun userForRequest(customerUser: User?): User = sessions.userForRequest(customerUser)

    internal suspend fun eventWithQueue(
        events: List<TriggerEvent>, raisedAt: Date, pageContext: PageContext, options: Options,
        identity: SessionManager.Request, delivery: EventSubmission,
    ): CampaignIdsResponse? {
        var reservation: EventReservation? = null
        try {
            if (!delivery.isCurrent()) return null
            // The session id is never stored. On a cold start the body names the stored uid and,
            // when a session of that same uid is open in memory by now, its ses: a body that
            // reaches the queue without it would make a replay open another session. A session of
            // another uid (after a restore or a server-assigned uid) is never borrowed.
            val originalUser = identity.storedUid?.await()?.let { uid ->
                sessions.cachedUser().takeIf { it.uid == uid && !it.ses.isNullOrEmpty() } ?: User(uid = uid)
            } ?: identity.knownUser ?: User()
            val originalBody = buildJsonObject {
                put("sec", json.encodeToJsonElement(delivery.section))
                put("device", json.encodeToJsonElement(device()))
                put("data", encodeEvents(json, events, raisedAt))
                put("user", json.encodeToJsonElement(originalUser))
                put("ctx", json.encodeToJsonElement(mixPageContextAttributes(pageContext)))
                put("options", json.encodeToJsonElement(options))
            }
            val lifetime = identity.eventIdentity
            val owner = lifetime?.let { EventOwner(it.token.await(), it.process, it.version) }
            reservation = delivery.queue.reserve(originalBody.toString(), raisedAt.time, delivery.epoch, owner)
            if (!delivery.isCurrent()) return null
            return sessions.execute(identity, { it.user }, deliverAlways = true) { requestUser ->
                if (!delivery.isCurrent()) return@execute null
                // acquire() already implements main's live ownership: freeze known owners only.
                val body = JsonObject(originalBody + ("user" to json.encodeToJsonElement(requestUser))).toString()
                val raw = reservation?.let { delivery.queue.sendReserved(it, body) }
                    ?: if (reservation == null) delivery.queue.submit(body, raisedAt.time, delivery.epoch, owner) else null
                // Delivered: an empty or unreadable answer names no user, so no identity is taken
                // from it and the session it was setting up is released (null ends execute).
                raw?.let { readEventAnswer(it) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            Logger.e(TAG, "Event delivery failed: ${error.javaClass.simpleName}", sendToBack = false)
            return null
        } finally { reservation?.let { delivery.queue.release(it) } }
    }

    /**
     * Logs [report] locally and sends it to sdk-sentry under the report rules. The message is
     * stable (`[EventQueue] ...`): counts and the Retry-After delay go to `extra`, and an HTTP
     * status in the message counts as its class, whatever the entries or statuses it covers.
     * The delivery limiter holds delivered types for the launch and permits undelivered retries.
     * Returns the background send, or null.
     */
    internal fun reportEventQueue(report: QueueReport): kotlinx.coroutines.Job? {
        val warning = LogMessageLevel.WARNING
        val error = LogMessageLevel.ERROR
        fun configuration(status: Int, context: String) = QueueDiagnostic(EVENT_QUEUE,
            "Event delivery refused by configuration: HTTP ${if (status == 0) "3xx" else status.toString()}",
            error, mapOf("context" to context))
        val (prefix, text, level, extra) = when (report) {
            is QueueReport.Dropped -> {
                val reason = report.reason.wire + (report.status?.let { " $it" } ?: "")
                val errors = report.errors.take(QueueReport.MAX_DESCRIPTIONS).map(QueueReport::boundedDescription)
                QueueDiagnostic(EVENT_QUEUE, "Event queue dropped entries: $reason", warning, buildMap {
                    put("count", report.count.toString())
                    errors.firstOrNull()?.let { put("error", it) }
                    if (errors.isNotEmpty()) put("errors", errors.joinToString("; "))
                })
            }
            is QueueReport.ServerIncident -> QueueDiagnostic(EVENT_QUEUE,
                "Event delivery failed" + (report.status?.let { ": HTTP $it" } ?: "") +
                    (if (report.retryAfterMillis != null) " (Retry-After)" else ""),
                warning, report.retryAfterMillis?.let { mapOf("retryAfterMs" to it.toString()) }.orEmpty())
            is QueueReport.ConfigurationPause ->
                configuration(report.status, "queue paused")
            is QueueReport.ConfigurationRefused ->
                configuration(report.status, "sent without the queue")
            is QueueReport.RejectedOutsideQueue -> QueueDiagnostic(EVENT_QUEUE,
                "Event rejected" + (report.status?.let { ": HTTP $it" } ?: ""), warning,
                mapOf("error" to QueueReport.boundedDescription(report.error)))
            is QueueReport.LocalFailure -> QueueDiagnostic(EVENT_QUEUE,
                "Event send failed locally: ${QueueReport.boundedDescription(report.type)}", error)
            is QueueReport.StorageFailure -> QueueDiagnostic(EVENT_QUEUE,
                "Event queue storage unavailable: ${report.operation.name.lowercase()} ${QueueReport.boundedDescription(report.type)}",
                if (report.operation == StorageOperation.WRITE) error else warning)
            is QueueReport.Unreadable -> QueueDiagnostic(EVENT_QUEUE, "Event queue entries unreadable", error,
                mapOf("lost" to report.lost.toString(), "futureVersion" to report.futureVersion.toString()))
            QueueReport.UnreadableResponse -> QueueDiagnostic(EVENT_QUEUE, "Event response unreadable", warning)
            QueueReport.BodyTooLarge -> QueueDiagnostic(EVENT_QUEUE, "Event too large to persist", warning)
            // The type every other TLS failure reports under: one warning per launch in total.
            QueueReport.Tls -> QueueDiagnostic(ReportPolicy.TLS_PREFIX, ReportPolicy.TLS_MESSAGE, warning)
        }
        val local = if (extra.isEmpty()) text else "$text $extra"
        if (level == error) Logger.e(prefix, local, sendToBack = false) else Logger.w(prefix, local)
        // No cause: the queue has already classified the failure, and a disk IOException is reported.
        return Logger.send("[$prefix] $text", "", level, extra, cause = null)
    }

    private data class QueueDiagnostic(
        val prefix: String, val text: String, val level: LogMessageLevel, val extra: Map<String, String> = emptyMap(),
    )

    internal fun prepareEventDelivery(): EventSubmission? {
        if (!usesSdkEventQueue) return null
        val sdk = GravitySDK.initializedInstanceOrNull ?: return null
        val queue = sdk.eventOutbox
        return EventSubmission(queue, queue.epoch, sdk.section)
    }

    internal suspend fun sendDeferredEvent(
        entry: QueuedEvent, apiKey: String, resolve: suspend (String) -> QueuedEvent?,
    ): EventDeliveryResponse? {
        if (entry.hasUserIdentity() || entry.finalAnonymous ||
            !sessions.matchesEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion)) {
            return resolve(entry.body)?.let { sendQueuedEvent(it, apiKey, wakesQueue = false) }
                ?.also { if (it.status in 200..299) readEventAnswer(it.body) }
        }
        val request = sessions.snapshot()
        var delivered: EventDeliveryResponse? = null
        sessions.execute(request, {
            if (sessions.isEventIdentityCurrent(request)) it.user else null
        }, deliverAlways = true, canAdopt = { sessions.isEventIdentityCurrent(request) }) { user ->
            val original = json.parseToJsonElement(entry.body) as JsonObject
            val proposed = JsonObject(original + ("user" to json.encodeToJsonElement(user))).toString()
            val resolved = resolve(proposed) ?: return@execute null
            val response = sendQueuedEvent(resolved, apiKey, wakesQueue = false)
            delivered = response
            val answer = if (response.status in 200..299) readEventAnswer(response.body) else null
            val serverUser = if (!resolved.finalAnonymous && sessions.isEventIdentityCurrent(request)) answer?.user else null
            DeferredEventDelivery(response, serverUser)
        }
        return delivered
    }

    /**
     * The answer to a delivered `/event` (any 2xx, whatever its Content-Type), or null when its
     * body is empty or cannot be read (not JSON, not an object, fields of the wrong type). An
     * unreadable body is still a delivery: it reports [QueueReport.UnreadableResponse] under the
     * delivery limiter and nothing else. Neither the body nor anything read from it goes into
     * the report.
     */
    private fun readEventAnswer(body: String): CampaignIdsResponse? {
        if (body.isBlank()) return null
        return try {
            parseCampaignIdsResponse(body)
        } catch (_: Exception) {
            reportEventQueue(QueueReport.UnreadableResponse)
            null
        }
    }

    private data class DeferredEventDelivery(val response: EventDeliveryResponse, val user: User?)

    /**
     * The route is the current `proxyUrl`, read per send; the stored body goes out unchanged. An
     * online send ([wakesQueue]) wakes the queue on a 2xx; a deferred one from the queue does not.
     */
    internal suspend fun sendQueuedEvent(entry: QueuedEvent, apiKey: String, wakesQueue: Boolean = true): EventDeliveryResponse {
        val url = "${endpoint()}$EVENT"
        val uri = java.net.URI(url)
        require(uri.scheme?.lowercase() in listOf("http", "https") && uri.host != null) { "Invalid event endpoint" }
        val response = client.post(url) {
            expectSuccess = false
            if (!wakesQueue) attributes.put(NoQueueWake, Unit)
            header("Authorization", "Bearer $apiKey")
            setBody(TextContent(entry.body, ContentType.Application.Json))
        }
        return EventDeliveryResponse(
            response.status.value,
            response.body<String>(),
            response.headers.getAll(HttpHeaders.RetryAfter).orEmpty(),
        )
    }

    private fun mixPageContextAttributes(pageContext: PageContext): PageContext {
        val attributes = pageContext.attributes.toMutableMap()
        attributes.putAll(contextAttributes())
        return pageContext.copy(attributes = attributes)
    }


}

fun JSONObject.toMap(): Map<String, Any> {
    val map = mutableMapOf<String, Any>()
    val keysItr: Iterator<String> = this.keys()
    while (keysItr.hasNext()) {
        val key = keysItr.next()
        val rawValue = this.get(key)
        if (rawValue == JSONObject.NULL) continue
        var value: Any = rawValue
        when (value) {
            is JSONArray -> value = value.toList()
            // variables keep nulls and unknown keys for Variables.raw
            is JSONObject -> value = if (key == VARIABLES_KEY) value.toRawMap() else value.toMap()
        }
        map[key] = value
    }
    return map
}

fun JSONArray.toList(): List<Any> {
    val list = mutableListOf<Any>()
    for (i in 0 until this.length()) {
        val rawValue = this[i]
        if (rawValue == JSONObject.NULL) continue
        var value: Any = rawValue
        when (value) {
            is JSONArray -> value = value.toList()
            is JSONObject -> value = value.toMap()
        }
        list.add(value)
    }
    return list
}

private const val VARIABLES_KEY = "variables"

/** Converts to plain Kotlin values keeping JSON nulls, unlike [toMap]. */
internal fun JSONObject.toRawMap(): Map<String, Any?> {
    val map = linkedMapOf<String, Any?>()
    val keysItr: Iterator<String> = this.keys()
    while (keysItr.hasNext()) {
        val key = keysItr.next()
        map[key] = this.get(key).toRawValue()
    }
    return map
}

internal fun JSONArray.toRawList(): List<Any?> {
    return (0 until this.length()).map { this[it].toRawValue() }
}

private fun Any.toRawValue(): Any? = when (this) {
    JSONObject.NULL -> null
    is JSONObject -> toRawMap()
    is JSONArray -> toRawList()
    else -> this
}

/** Drops JSON nulls at every level, the shape typed fromJson parsers expect. */
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.withoutNulls(): Map<String, Any> {
    val map = linkedMapOf<String, Any>()
    for ((key, value) in this) {
        map[key] = value?.withoutNulls() ?: continue
    }
    return map
}

@Suppress("UNCHECKED_CAST")
private fun Any.withoutNulls(): Any = when (this) {
    is Map<*, *> -> (this as Map<String, Any?>).withoutNulls()
    is List<*> -> mapNotNull { it?.withoutNulls() }
    else -> this
}

/** Parses a /choose answer into the model and the raw JSON of the same body. */
internal fun parseContentResponse(body: String): GravityDataResponse<ContentResponse> {
    val jsonObject = JSONObject(body)
    return GravityDataResponse(
        data = ContentResponse.fromJson(jsonObject.toMap()),
        json = jsonObject.toRawMap(),
    )
}
