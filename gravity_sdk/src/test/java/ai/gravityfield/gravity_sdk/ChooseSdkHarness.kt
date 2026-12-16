package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.network.*
import ai.gravityfield.gravity_sdk.utils.Logger
import android.os.Looper
import androidx.activity.ComponentActivity
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CopyOnWriteArrayList

/** Test-only replacement of existing private dependencies; SDK entrypoints remain under test. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ChooseSdkHarness(activityClass:Class<out ComponentActivity> = ComponentActivity::class.java) : AutoCloseable {
    val clock = TestCoroutineScheduler()
    val dispatcher = StandardTestDispatcher(clock)
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val activity = Robolectric.buildActivity(activityClass).setup().visible().apply {
        // A preceding explicit-frame scene may leave the shared Choreographer paused.
        // Finish the new host's first layout before asking Robolectric to focus it.
        shadowOf(Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.MILLISECONDS)
    }.windowFocusChanged(true)
    val callbacks = CopyOnWriteArrayList<TrackingEvent>()
    var onTracking: ((TrackingEvent) -> Unit)? = null
    val prepared = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<Pair<String, JSONObject>>()
    var responseGate: CompletableDeferred<Unit>? = null
    var visitGate: CompletableDeferred<Unit>? = null
    val visitEntered = CompletableDeferred<Unit>()
    val responseEntered = CompletableDeferred<Unit>()
    private val reporting = SdkConfiguration.snapshot.errorReportingEnabled
    val sdk: GravitySDK
    private val repo = GravityRepository.instance
    private fun field(target: Any, name: String) = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private val clientField = field(repo, "client")
    private val previousClient = clientField.get(repo)
    val batcher = field(repo, "chooseBatcher").get(repo) as RequestBatcher<*, *>
    private val scopeField = field(batcher, "scope")
    private val previousScope = scopeField.get(batcher)
    private val client = HttpClient(MockEngine(MockEngineConfig().apply {
        dispatcher = UnconfinedTestDispatcher(clock)
        addHandler { request ->
            val body = JSONObject((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            val path = request.url.encodedPath
            requests += path to body
            if (path.endsWith("/choose")) { responseEntered.complete(Unit); responseGate?.await() }
            if (path.endsWith("/visit")) { visitEntered.complete(Unit); visitGate?.await() }
            val answer = if (path.endsWith("/choose")) CONTENT else """{"user":{"uid":"u","ses":"s"},"campaigns":[{"campaignId":"101","priority":1}]}"""
            respond(answer, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
    })) {
        defaultRequest { contentType(ContentType.Application.Json) }
        install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
    }
    init {
        SdkConfiguration.update { it.copy(errorReportingEnabled = false) }
        GravitySDK.initialize(activity.get(), "key", "sdk-review-${java.util.UUID.randomUUID()}", { callbacks += it; onTracking?.invoke(it) },
            inAppPreparation = InAppPreparation { content, _ -> prepared += content.contentId; null })
        sdk = GravitySDK.instance
        sdk.setUser("custom", "session")
        clientField.set(repo, client)
        scopeField.set(batcher, scope)
        field(sdk, "ioScope").set(sdk, CoroutineScope(SupervisorJob() + dispatcher))
    }
    val chooseCount get() = requests.count { it.first.endsWith("/choose") }
    fun pump() { clock.runCurrent(); shadowOf(Looper.getMainLooper()).idle(); clock.runCurrent() }
    fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (!condition()) { pump(); check(System.nanoTime() < deadline) { "SDK condition did not complete" }; Thread.yield() }
    }
    fun advance(ms: Long) { clock.advanceTimeBy(ms); pump() }
    override fun close() {
        responseGate?.complete(Unit)
        visitGate?.complete(Unit)
        GravitySDK.instance.dispose()
        batcher.invalidate { true }
        scope.cancel(); pump()
        scopeField.set(batcher, previousScope)
        clientField.set(repo, previousClient)
        client.close()
        activity.pause().stop().destroy()
        SdkConfiguration.update { it.copy(errorReportingEnabled = reporting) }
    }
    companion object {
        val PAGE = PageContext(ContextType.OTHER, emptyList(), "/sdk-review")
        const val CONTENT = """{"user":{"uid":"u","ses":"s"},"data":[{"selector":"a","payload":[{"campaignId":"101","experienceId":"e","variationId":"v","decisionId":"d","contents":[{"contentId":"review-content","deliveryMethod":"modal","contentType":"native","variables":{"elements":[{"type":"text","text":"Visible"}]}}]}]}]}"""
    }
}
