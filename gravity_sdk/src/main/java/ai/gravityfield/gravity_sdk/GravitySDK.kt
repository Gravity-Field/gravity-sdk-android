package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.GravitySDK.Companion.initialize
import ai.gravityfield.gravity_sdk.assistant.AssistantActionPlan
import ai.gravityfield.gravity_sdk.assistant.AssistantController
import ai.gravityfield.gravity_sdk.assistant.access.AssistantSecureStorage
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.Action
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CancelEvent
import ai.gravityfield.gravity_sdk.models.ContentCloseEngagement
import ai.gravityfield.gravity_sdk.models.ContentEngagement
import ai.gravityfield.gravity_sdk.models.ContentImpressionEngagement
import ai.gravityfield.gravity_sdk.models.ContentLoadEvent
import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.ContentVisibleImpressionEngagement
import ai.gravityfield.gravity_sdk.models.CopyEvent
import ai.gravityfield.gravity_sdk.models.DeliveryMethod
import ai.gravityfield.gravity_sdk.models.Event
import ai.gravityfield.gravity_sdk.models.FollowDeeplinkEvent
import ai.gravityfield.gravity_sdk.models.FollowUrlEvent
import ai.gravityfield.gravity_sdk.models.GravityDataResponse
import ai.gravityfield.gravity_sdk.models.InAppPreparation
import ai.gravityfield.gravity_sdk.models.Item
import ai.gravityfield.gravity_sdk.models.NotificationPermissionStatus
import ai.gravityfield.gravity_sdk.models.OnClickModel
import ai.gravityfield.gravity_sdk.models.Options
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.ProductClickEngagement
import ai.gravityfield.gravity_sdk.models.ProductEngagement
import ai.gravityfield.gravity_sdk.models.ProductVisibleImpressionEngagement
import ai.gravityfield.gravity_sdk.models.RequestPushEvent
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.models.Slot
import ai.gravityfield.gravity_sdk.models.TemplateSystemName
import ai.gravityfield.gravity_sdk.models.TrackingEvent
import ai.gravityfield.gravity_sdk.models.TriggerEvent
import ai.gravityfield.gravity_sdk.models.UISettings
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.models.assistant.AssistantActionHandler
import ai.gravityfield.gravity_sdk.models.assistant.AssistantInteractionResult
import ai.gravityfield.gravity_sdk.models.assistant.AssistantOpenResult
import ai.gravityfield.gravity_sdk.models.assistant.AssistantPrepareResult
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductAction
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductBlockBuilder
import ai.gravityfield.gravity_sdk.models.assistant.AssistantProductRef
import ai.gravityfield.gravity_sdk.models.assistant.AssistantSettings
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCacheStore
import ai.gravityfield.gravity_sdk.models.internal.ScrollPosition
import ai.gravityfield.gravity_sdk.models.internal.ScrollProvider
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.CampaignIdsResponse
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.network.EngagementTransport
import ai.gravityfield.gravity_sdk.network.EventDestination
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.prefs.Prefs
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.ui.GravityAssistantContent
import ai.gravityfield.gravity_sdk.ui.GravityBottomSheetContent
import ai.gravityfield.gravity_sdk.ui.GravityFullScreenContent
import ai.gravityfield.gravity_sdk.ui.GravityModalContent
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent1
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent2
import ai.gravityfield.gravity_sdk.ui.LocalModalImpression
import ai.gravityfield.gravity_sdk.ui.LocalPresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.PresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.SnackbarVisibilityDetector
import ai.gravityfield.gravity_sdk.ui.hasProductsGrid
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import ai.gravityfield.gravity_sdk.utils.DeviceUtils
import ai.gravityfield.gravity_sdk.utils.InAppPresentation
import ai.gravityfield.gravity_sdk.utils.InAppPresentationGate
import ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.Logger
import ai.gravityfield.gravity_sdk.utils.ModalImpressionSession
import ai.gravityfield.gravity_sdk.utils.PresentationRevision
import ai.gravityfield.gravity_sdk.utils.ProductEventService
import ai.gravityfield.gravity_sdk.utils.QueuedVisibleImpression
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionDelivery
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionOwner
import ai.gravityfield.gravity_sdk.utils.VisibleImpressionStore
import ai.gravityfield.gravity_sdk.utils.finishVisibleImpression
import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.MarginLayoutParams
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

typealias ProductFilter = (Slot) -> Boolean
typealias GravityEventCallback = (TrackingEvent) -> Unit

class GravitySDK private constructor(
    internal val apiKey: String,
    internal val section: String,
    internal val gravityEventCallback: GravityEventCallback,
    internal val productViewBuilder: ProductViewBuilder?,
    internal val productFilter: ProductFilter?,
    internal val uiSettings: UISettings?,
    private val inAppPreparation: InAppPreparation?,
    private val context: Context?,
) {

    companion object {
        @Volatile private var _instance: GravitySDK? = null
        private val initializedInstances = MutableStateFlow<GravitySDK?>(null)
        private val uninitializedInstance by lazy {
            GravitySDK("", "", {}, null, null, null, null, null)
        }
        private val deliveryDispatcher = Executors.newSingleThreadExecutor { task ->
            Thread(task, "gravity-wrimp-io").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        // Persistence submitted by an existing window survives SDK replacement and dispose().
        private val persistenceScope = CoroutineScope(deliveryDispatcher + SupervisorJob())
        private val trackingSettingsLock = Any()
        private var fetchContentOnTrack = true
        private var contentTimeoutMillis = 10_000L
        private val userIdListenerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

        /** UID methods are available before [initialize]; storage calls await its Context. */
        val instance: GravitySDK
            get() = _instance ?: uninitializedInstance

        /** Whether [initialize] has configured the SDK; a user-ID-only placeholder is not initialized. */
        val isInitialized: Boolean
            get() = _instance != null

        // Inline placements can be composed before the host has configured the SDK.
        internal suspend fun awaitInitializedInstance(): GravitySDK =
            _instance ?: initializedInstances.filterNotNull().first { it === _instance }

        private const val TAG = "SDK"

        fun initialize(
            context: Context,
            apiKey: String,
            section: String,
            gravityEventCallback: GravityEventCallback,
            productViewBuilder: ProductViewBuilder? = null,
            productFilter: ProductFilter? = null,
            uiSettings: UISettings? = null,
            logLevel: LogLevel = LogLevel.NONE,
        ) {
            initialize(context, apiKey, section, gravityEventCallback, productViewBuilder,
                productFilter, uiSettings, logLevel, inAppPreparation = null)
        }

        fun initialize(
            context: Context,
            apiKey: String,
            section: String,
            gravityEventCallback: GravityEventCallback,
            productViewBuilder: ProductViewBuilder? = null,
            productFilter: ProductFilter? = null,
            uiSettings: UISettings? = null,
            logLevel: LogLevel = LogLevel.NONE,
            inAppPreparation: InAppPreparation?,
        ) {
            Logger.configure(logLevel)
            Prefs.initialize(context)
            DeviceUtils.initialize(context)
            AssistantSecureStorage.initialize(context)
            GravityRepository.sessionManager.initialize()
            _instance?.presentationGate?.reset()
            _instance?.stopDeliveryRuntime()
            _instance?.resetAssistantForNewUser()
            _instance = GravitySDK(
                apiKey,
                section,
                gravityEventCallback,
                productViewBuilder,
                productFilter,
                uiSettings,
                inAppPreparation,
                context.applicationContext,
            )
            _instance?.startDeliveryRuntime()
            initializedInstances.value = _instance
        }

        /** No preparation configured passes the content through unchanged; otherwise delegates to it. */
        internal suspend fun resolvedContent(
            content: CampaignContent,
            campaign: Campaign,
            preparation: InAppPreparation?,
        ): CampaignContent? {
            if (preparation == null) return content
            return preparation.prepare(content, campaign)
        }
    }

    private val applicationContext: Context
        get() = context ?: throw Exception("GravitySDK has not been initialized")

    private fun requireInitialized() {
        if (context == null) throw Exception("GravitySDK has not been initialized")
    }

    private var options = Options()

    private var contentSettings = ContentSettings()
    private val queueFileName = MessageDigest.getInstance("SHA-256")
        .digest((apiKey + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
    private val visibleImpressionStore by lazy {
        VisibleImpressionStore.open(
            key = applicationContext.packageName + ":" + queueFileName,
            file = { File(applicationContext.noBackupFilesDir, "gravity-wrimp/$queueFileName.json") },
            onCorrupt = { Logger.e(TAG, "Discarding unreadable WRIMP queue: ${it.message}", it, sendToBack = false) },
        )
    }
    private fun currentIdentity(): String? = identity(GravityRepository.instance.userForRequest(user))
    private fun identity(user: User): String = user.custom?.let { "custom:$it" } ?: user.uid?.let { "uid:$it" }
        ?: VisibleImpressionStore.ANONYMOUS_IDENTITY
    internal val presentationGate = InAppPresentationGate(
        deliveryPending = { visibleImpressionStore.blocks(it, currentIdentity()) },
    )
    internal val visibleImpressionDelivery by lazy {
        VisibleImpressionDelivery(
            send = { GravityRepository.instance.trackEngagementEvent(listOf(it), apiKey) },
            retryable = EngagementTransport::isRetryable,
            store = visibleImpressionStore,
            complete = { entry, remove -> finishVisibleImpression(entry, true, impressionOwner, _instance?.impressionOwner, remove) },
            discard = { entry, remove -> finishVisibleImpression(entry, false, impressionOwner, _instance?.impressionOwner, remove) },
        )
    }
    private val impressionOwner get() = VisibleImpressionOwner(queueFileName, presentationGate, ::currentIdentity)
    // Deliberately independent of UI scopes and dispose(): a visible show must finish delivery.
    private val deliveryScope = CoroutineScope(deliveryDispatcher + SupervisorJob())
    private val deliveryWake = Channel<Unit>(Channel.CONFLATED)
    private val connectivity by lazy {
        applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { resumeVisibleImpressions() }
    }
    private fun resumeVisibleImpressions() {
        deliveryWake.trySend(Unit)
    }
    private fun startDeliveryRuntime() {
        try { connectivity.registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback) }
        catch (e: RuntimeException) { Logger.e(TAG, "Connectivity observer unavailable: ${e.message}") }
        resumeVisibleImpressions()
        deliveryScope.launch {
            while (true) {
                // No periodic wakeups with an empty queue, including after dispose().
                if (!visibleImpressionStore.hasWork()) deliveryWake.receive()
                else withTimeoutOrNull(30_000) { deliveryWake.receive() }
                try { visibleImpressionDelivery.resume() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { Logger.e(TAG, "Visible impression queue: ${e.message}", e) }
            }
        }
    }
    private fun stopDeliveryRuntime() {
        try { connectivity.unregisterNetworkCallback(networkCallback) } catch (_: RuntimeException) { }
        deliveryScope.cancel()
    }

    private fun modalImpression(content: CampaignContent, campaign: Campaign): ModalImpressionSession {
        val originalUser = GravityRepository.instance.userForRequest(user)
        val campaignId = presentationGate.campaignId(content.contentId)
            ?: campaign.payload.firstOrNull()?.campaignId ?: content.contentId
        val originalIdentity = sessions.snapshot()
        return ModalImpressionSession {
            if (content.deliveryMethod == DeliveryMethod.SNACK_BAR && !sessions.isCurrent(originalIdentity)) false
            else contentEventService.sendModalVisibleImpression(this, content, campaign, originalUser, campaignId)
        }
    }

    internal fun enqueueModalVisibleImpression(
        content: CampaignContent, originalUser: User, campaignId: String, onPersisted: () -> Unit = {},
    ): Boolean = presentationGate.scoped {
        val event = content.events?.find { it.type == Action.VISIBLE_IMPRESSION }
        if (event == null || event.urls.isEmpty()) {
            Logger.e(TAG, "Visible impression has no WRIMP URL")
            return@scoped false
        }
        val originalIdentity = identity(originalUser)
        val queued = QueuedVisibleImpression(
            campaignId = campaignId,
            contentId = content.contentId,
            identity = originalIdentity,
            urls = event.urls,
        )
        visibleImpressionStore.stage(queued, onPersisted)
        presentationGate.visibleDurable(content.contentId, queued.id)
        persistenceScope.launch {
            try { visibleImpressionDelivery.persistStaged() }
            catch (e: Exception) { Logger.e(TAG, "Cannot persist visible impression: ${e.message}", e) }
            // A still-open window can belong to a replaced SDK; wake the current store owner.
            val owner = _instance?.takeIf { it.queueFileName == queueFileName } ?: this@GravitySDK
            owner.resumeVisibleImpressions()
        }
        true
    }

    private val presentationRevision = PresentationRevision()
    private val inAppPresentations = InAppPresentationRegistry()
    private val sessions get() = GravityRepository.sessionManager
    internal val user: User? get() = sessions.customUser
    // Headless requests have no presentation reservation or lock dependency.
    private var headlessGeneration = 0L
    private var headlessDisposed = false
    /** Enables NoShow content fetching. Process-wide, including before and across initialize calls. */
    var isFetchContentOnTrack: Boolean
        get() = synchronized(trackingSettingsLock) { fetchContentOnTrack }
        set(value) { synchronized(trackingSettingsLock) { fetchContentOnTrack = value } }

    /** NoShow response age limit in milliseconds; process-wide. Negative values clamp to zero. */
    var staleContentTimeoutMillis: Long
        get() = synchronized(trackingSettingsLock) { contentTimeoutMillis }
        set(value) { synchronized(trackingSettingsLock) { contentTimeoutMillis = value.coerceAtLeast(0L) } }

    private fun automaticRequest(pageContext: PageContext, newScreen: Boolean) = presentationGate.scoped {
        if (newScreen) presentationRevision.invalidate()
        Triple(presentationGate.beginRequest(pageContext.location, newScreen), sessions.snapshot(), presentationRevision.current)
    }
    internal var proxyUrl: String? = null
    internal var notificationPermissionStatus = NotificationPermissionStatus.UNKNOWN

    @Volatile
    private var isPresentationLocked = false
    private var presentationLockListener: ((Boolean) -> Unit)? = null

    /** Blocks campaign presentation while the assistant is open, independently of [lockPresentation]. */
    @Volatile
    private var lockPresentationByAssistant = false
    private var assistantDismissController: DismissController? = null

    /** Restores the host window state changed while the assistant is open. */
    private var assistantWindowRestore: (() -> Unit)? = null
    private val assistantController = AssistantController(section)

    private val repository by lazy { GravityRepository.instance }
    private val contentEventService by lazy { ContentEventService.instance }
    private val productEventService by lazy { ProductEventService.instance }

    private val inlineViewCache = InlineViewCacheStore()
    private val inlineListViewCache = InlineViewCacheStore()

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    fun setOptions(
        options: Options?,
        contentSettings: ContentSettings?,
        proxyUrl: String?,
    ) {
        requireInitialized()
        this.options = options ?: Options()
        this.contentSettings = contentSettings ?: ContentSettings()
        this.proxyUrl = proxyUrl
    }

    fun setUser(userId: String, sessionId: String) {
        requireInitialized()
        val changed = presentationGate.scoped {
            val changed = user?.custom != userId || user?.ses != sessionId
            if (changed) invalidateUserContent()
            sessions.setUser(userId, sessionId)
            changed
        }
        if (changed) resetAssistantForNewUser()
    }

    private fun invalidateUserContent() {
        presentationGate.reset()
        presentationRevision.invalidate()
        inlineViewCache.clear()
        inlineListViewCache.clear()
    }

    /** Closes the chat before the reset: close analytics needs the dialog context that reset() erases. */
    private fun resetAssistantForNewUser() {
        // Must be Main.immediate: a queued dispatch would cancel a prepareAssistant started right after the user change.
        mainScope.launch(Dispatchers.Main.immediate) {
            closeAssistant()
            assistantController.reset()
        }
    }

    /**
     * Returns the stored server UID, waiting for any in-flight session.
     * Before the first [initialize], suspends until its Context is available, then reads storage.
     */
    suspend fun getUserId(): String? {
        awaitInitializedInstance()
        return withContext(Dispatchers.IO) { sessions.getUserId() }
    }

    /**
     * Sets the process-wide server user ID listener, delivered asynchronously on the main thread.
     * It survives [dispose] and repeated [initialize] calls; pass null to remove it.
     * Available before [initialize].
     */
    fun setUserIdListener(listener: ((String?) -> Unit)?) {
        sessions.setUserIdListener(listener?.let { callback ->
            { uid ->
                userIdListenerScope.launch {
                    try { callback(uid) }
                    catch (e: Exception) { Logger.e(TAG, "User ID listener failed: ${e.message}", e) }
                }
                Unit
            }
        })
    }

    internal fun userIdentitySnapshot(): SessionManager.Request = sessions.snapshot()
    internal fun withCurrentUser(
        identity: SessionManager.Request,
        stale: () -> Unit,
        update: () -> Unit,
    ) = presentationGate.scoped {
        if (sessions.isCurrent(identity)) update() else stale()
    }

    /**
     * Drops the session and any custom user set via [setUser], and removes the stored server UID.
     * Throws if the device refuses to remove it: the session and custom user are already dropped,
     * but the UID may still be on disk. The in-memory UID and listener are null even on failure;
     * the app decides whether to retry removal.
     * Before [initialize], clears memory immediately. If no identity has been published,
     * notification waits for storage and is sent only when a previous UID existed.
     * This call suspends until initialization provides Context and persistence finishes.
     */
    suspend fun resetUser() {
        val change = beginUserChange { sessions.beginReset() }
        change.await()
    }

    // A retained pre-initialization instance must invalidate the current SDK's content too.
    private fun beginUserChange(change: () -> SessionManager.Change): SessionManager.Change {
        val sdk = _instance ?: return change()
        val result = sdk.presentationGate.scoped {
            sdk.invalidateUserContent()
            change()
        }
        sdk.resetAssistantForNewUser()
        return result
    }

    /**
     * Restores a server UID obtained earlier from [getUserId], dropping the session and custom user.
     * The next request carries this UID; an unknown UID may be replaced by the server.
     * Trims surrounding whitespace and rejects an empty or blank UID with [IllegalArgumentException].
     * Throws if the device refuses to store the UID: the session and custom user are already dropped,
     * while the previous stored UID is retained. The next request uses that previous UID, or none.
     * A pre-initialization in-memory restore is rolled back with a listener notification on failure.
     * Before [initialize], accepts the change in memory and notifies the listener immediately;
     * this call suspends until initialization provides Context and persistence finishes.
     */
    suspend fun restoreUserId(uid: String) {
        val restored = uid.trim()
        require(restored.isNotEmpty()) { "uid must not be blank" }
        val change = beginUserChange { sessions.beginRestore(restored) }
        change.await()
    }

    fun setNotificationPermissionStatus(status: NotificationPermissionStatus) {
        requireInitialized()
        notificationPermissionStatus = status
    }

    fun setPresentationLockListener(listener: ((Boolean) -> Unit)?) {
        requireInitialized()
        presentationLockListener = listener
    }

    fun lockPresentation() {
        requireInitialized()
        isPresentationLocked = true
        presentationRevision.invalidate()
        Logger.i(TAG, "Presentation lock called, presentation is now locked")
        presentationLockListener?.invoke(true)
    }

    fun unlockPresentation() {
        requireInitialized()
        isPresentationLocked = false
        Logger.i(TAG, "Presentation unlock called, presentation is now unlocked")
        presentationLockListener?.invoke(false)
    }

    fun trackView(
        pageContext: PageContext,
        activityContext: Context,
    ) {
        requireInitialized()
        val (request, currentUser, revision) = automaticRequest(pageContext, true)
        ioScope.launch {
            try {
                val campaignIdsResponse =
                    repository.visit(pageContext, options, currentUser) ?: return@launch
                handleCampaignIdsResponse(campaignIdsResponse, pageContext, activityContext, request, currentUser, revision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "trackView error: ${e.message}")
            }
        }
    }

    fun triggerEvent(
        events: List<TriggerEvent>,
        pageContext: PageContext,
        activityContext: Context,
    ) {
        requireInitialized()
        // The event happened now; events without their own eventTime are sent with it
        val raisedAt = Date()
        val (request, currentUser, revision) = automaticRequest(pageContext, false)
        ioScope.launch {
            try {
                val campaignIdsResponse =
                    repository.event(events, raisedAt, pageContext, options, currentUser) ?: return@launch
                handleCampaignIdsResponse(campaignIdsResponse, pageContext, activityContext, request, currentUser, revision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "triggerEvent error: ${e.message}")
            }
        }
    }

    /**
     * Tracks a visit and returns the highest-priority campaign containing root content,
     * with the original /choose JSON and the chosen campaign’s non-negative delayTime (ms).
     * Returns without waiting for that delay; the app owns waiting and rendering.
     * Needs no Activity, never presents UI, and does not automatically track impressions.
     * Tries campaigns by descending priority, skipping failed requests and missing root content.
     * Returns null if no candidate yields content, fetching is disabled, tracking fails or results are stale.
     * Cancellation propagates. See [isFetchContentOnTrack] and [staleContentTimeoutMillis].
     * Only the accepted response emits [ContentLoadEvent] callbacks and sends configured onLoad URLs,
     * just like [getContentByCampaignIdWithDetails].
     */
    suspend fun trackViewNoShow(pageContext: PageContext): GravityDataResponse<ContentResponse>? =
        fetchAfterTracking(pageContext) { snapshot ->
            repository.visit(pageContext, snapshot.options, snapshot.identity)
        }

    /** Same as [trackViewNoShow], tracking [events] instead of a visit. */
    suspend fun triggerEventNoShow(
        events: List<TriggerEvent>,
        pageContext: PageContext,
    ): GravityDataResponse<ContentResponse>? {
        val raisedAt = Date()
        return fetchAfterTracking(pageContext) { snapshot ->
            repository.event(events, raisedAt, pageContext, snapshot.options, snapshot.identity)
        }
    }

    private data class HeadlessRequest(
        val generation: Long,
        val startedAtNanos: Long,
        val identity: SessionManager.Request,
        val options: Options,
        val contentSettings: ContentSettings,
    )

    private fun isHeadlessCurrent(request: HeadlessRequest): Boolean = presentationGate.scoped {
        !headlessDisposed && _instance === this && headlessGeneration == request.generation &&
            sessions.isCurrent(request.identity) &&
            System.nanoTime() - request.startedAtNanos <= TimeUnit.MILLISECONDS.toNanos(staleContentTimeoutMillis)
    }

    private suspend fun fetchAfterTracking(
        pageContext: PageContext,
        track: suspend (HeadlessRequest) -> CampaignIdsResponse?,
    ): GravityDataResponse<ContentResponse>? {
        requireInitialized()
        val snapshot = presentationGate.scoped {
            HeadlessRequest(headlessGeneration, System.nanoTime(),
                sessions.snapshot(), options, contentSettings)
        }
        return withContext(Dispatchers.IO) {
            try {
                // Staleness suppresses content only; the visit/event must still be sent.
                val triggered = track(snapshot) ?: return@withContext null
                if (!canFetchHeadless(snapshot)) return@withContext null
                for (id in triggered.campaigns.sortedByDescending { it.priority ?: 0 }) {
                    if (!canFetchHeadless(snapshot)) return@withContext null
                    val result = getContentByCampaignIdWithDetails(
                        campaignId = id.campaignId,
                        pageContext = pageContext,
                        currentUser = snapshot.identity,
                        requestOptions = snapshot.options,
                        requestContentSettings = snapshot.contentSettings,
                        notifyContentLoaded = false,
                    )
                    if (!canFetchHeadless(snapshot)) return@withContext null
                    val contents = result?.data?.data?.firstOrNull()?.payload?.firstOrNull()?.contents
                    if (contents?.any { it.step == null } != true) continue
                    return@withContext presentationGate.scoped {
                        if (!canFetchHeadless(snapshot)) return@scoped null
                        val accepted = result.copy(delayTime = (id.delayTime ?: 0).coerceAtLeast(0))
                        sendContentLoaded(accepted.data, accepted.delayTime)
                        accepted
                    }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Headless tracking failed: ${e.message}", e)
                null
            }
        }
    }

    private fun canFetchHeadless(request: HeadlessRequest): Boolean = presentationGate.scoped {
        isFetchContentOnTrack && isHeadlessCurrent(request)
    }

    suspend fun getContentBySelector(
        selector: String,
        pageContext: PageContext,
    ): ContentResponse? = getContentBySelector(selector, pageContext, rules = null)

    /**
     * Same request with recommendation [rules], sent in this request's `data[].rules`.
     * Null sends no `rules` key, exactly like the overload without rules; an empty list sends `[]`.
     */
    suspend fun getContentBySelector(
        selector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): ContentResponse? {
        return getContentBySelectorWithDetails(selector, pageContext, rules)?.data
    }

    /**
     * Same as [getContentBySelector], plus the raw JSON of the same response,
     * for rendering the content yourself. Does not show anything. delayTime is always 0.
     */
    suspend fun getContentBySelectorWithDetails(
        selector: String,
        pageContext: PageContext,
    ): GravityDataResponse<ContentResponse>? = getContentBySelectorWithDetails(selector, pageContext, rules = null)

    /**
     * Same request with recommendation [rules], sent in this request's `data[].rules`.
     * Null sends no `rules` key, exactly like the overload without rules; an empty list sends `[]`.
     */
    suspend fun getContentBySelectorWithDetails(
        selector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): GravityDataResponse<ContentResponse>? {
        requireInitialized()
        val identity = sessions.snapshot()
        val response = repository.chooseBySelectorWithDetails(
            selector = selector,
            options = options,
            contentSettings = contentSettings,
            identity = identity,
            pageContext = pageContext,
            rules = rules,
        ) ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(identity)) return@scoped null
            sendContentLoaded(response.data)
            response
        }
    }

    fun setAssistantProductBlockBuilder(builder: AssistantProductBlockBuilder) {
        assistantController.productBlockBuilder = builder
    }

    fun setAssistantActionHandler(handler: AssistantActionHandler) {
        assistantController.actionHandler = handler
    }

    /**
     * Sets the assistant settings; required before [prepareAssistant].
     * Changing the access mode closes the chat and resets the assistant, as a user change does.
     * Must be called on the main thread.
     */
    fun setAssistantSettings(settings: AssistantSettings) {
        val previous = assistantController.settings
        assistantController.settings = settings
        if (previous != null && previous.access != settings.access) resetAssistantForNewUser()
    }

    /**
     * Loads the assistant start screen for the given page context.
     * Show the assistant entry point only after [AssistantPrepareResult.Ready].
     * Settings, the product block builder and the action handler must be set beforehand.
     * [timeoutMillis] covers the campaign request, the user id and the access token.
     * Cancelling the calling coroutine throws [CancellationException];
     * [AssistantPrepareResult.Cancelled] means the assistant was reset, for example by an identity change.
     */
    suspend fun prepareAssistant(
        assistantSelector: String,
        pageContext: PageContext,
        timeoutMillis: Long = 10_000,
    ): AssistantPrepareResult {
        return assistantController.prepare(
            assistantSelector = assistantSelector,
            pageContext = pageContext,
            timeoutMillis = timeoutMillis,
            options = options,
            contentSettings = contentSettings,
            identity = userIdentitySnapshot(),
            destination = EventDestination(section, apiKey, proxyUrl),
        )
    }

    /**
     * Opens the prepared assistant chat over the given activity, which must be at least started.
     * Must be called on the main thread; otherwise returns [AssistantOpenResult.InvalidPresenter].
     */
    fun openAssistant(activityContext: Context): AssistantOpenResult {
        if (!isMainThread()) {
            Logger.e(TAG, "openAssistant must be called on the main thread")
            return AssistantOpenResult.InvalidPresenter
        }

        if (lockPresentationByAssistant) {
            Logger.i(TAG, "Assistant is already presented")
            return AssistantOpenResult.AlreadyOpen
        }

        if (assistantController.config == null && assistantController.dialogState.items.isEmpty()) {
            Logger.i(TAG, "Assistant is not prepared")
            return AssistantOpenResult.NotReady
        }

        val activity = findOwner<Activity>(activityContext)
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return AssistantOpenResult.InvalidPresenter
        }

        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        if (lifecycle != null && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            Logger.e(TAG, "Assistant presenter is not visible")
            return AssistantOpenResult.InvalidPresenter
        }

        if (activity.window?.decorView !is ViewGroup) {
            return AssistantOpenResult.InvalidPresenter
        }

        val dismissController = DismissController()
        assistantDismissController = dismissController
        lockPresentationByAssistant = true

        val window = activity.window
        val previousSoftInputMode = window.attributes.softInputMode
        window.setSoftInputMode(assistantSoftInputMode(previousSoftInputMode))

        assistantWindowRestore = {
            WindowInsetsControllerCompat(window, window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
            window.setSoftInputMode(previousSoftInputMode)
        }

        fun dismiss() {
            if (assistantDismissController !== dismissController) return
            assistantDismissController = null
            lockPresentationByAssistant = false
            restoreAssistantWindow()
            dismissController.dismiss()
        }

        val host = InAppHost(activity)

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onDetach = {
                if (assistantDismissController === dismissController) {
                    assistantDismissController = null
                    lockPresentationByAssistant = false
                    assistantWindowRestore = null
                    Logger.i(TAG, "Assistant overlay detached, presentation unlocked")
                }

                assistantController.onAssistantClosed()
            },
        ) {
            GravityAssistantContent(
                // Read during composition: preparation may replace the start screen while the chat is open.
                startScreen = assistantController.config?.startScreen,
                isPreparing = assistantController.isPreparing,
                startScreenError = assistantController.startScreenError,
                state = assistantController.dialogState,
                productBlockBuilder = assistantController.productBlockBuilder,
                copyEnabled = assistantController.copyEnabled,
                onSuggestClick = assistantController::sendSuggestion,
                onSuggestShown = assistantController::onSuggestionShown,
                onAnswerItemShown = assistantController::onAnswerItemShown,
                onSendMessage = assistantController::sendMessage,
                onButtonClick = { itemId ->
                    performAssistantAction(assistantController.planButtonAction(itemId))
                },
                onFeedback = assistantController::rate,
                onRetry = assistantController::retry,
                onNewChat = assistantController::startNewChat,
                showDialogsButton = assistantController.canOpenDialogs,
                dialogsList = assistantController.dialogsList,
                listDialog = assistantController.listDialog,
                onOpenDialogs = assistantController::openDialogs,
                onCloseDialogs = assistantController::closeDialogs,
                onSelectDialog = assistantController::selectDialog,
                onBackToDialogs = assistantController::backToDialogs,
                onClose = ::dismiss,
            )
        }

        assistantController.onAssistantOpened()

        return AssistantOpenResult.Opened
    }

    /**
     * Soft input mode for the chat, keeping the state bits of [previous].
     * On API 30+ the chat pads itself by the IME inset; below that the window is resized.
     */
    private fun assistantSoftInputMode(previous: Int): Int {
        val adjust = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        return (previous and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE) or adjust
    }

    /** Closes the assistant if it is open. Must be called on the main thread. */
    fun closeAssistant() {
        if (!isMainThread()) {
            mainScope.launch { closeAssistant() }
            return
        }

        val dismissController = assistantDismissController ?: return
        assistantDismissController = null
        lockPresentationByAssistant = false
        restoreAssistantWindow()
        dismissController.dismiss()
    }

    /**
     * Hides the keyboard and restores the previous soft input mode.
     * Call before removing the overlay so the host relayout happens under the chat.
     */
    private fun restoreAssistantWindow() {
        val restore = assistantWindowRestore ?: return
        assistantWindowRestore = null
        try {
            restore()
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to restore window after assistant: ${e.message}", e)
        }
    }

    /**
     * Reports an impression or a tap on an assistant product card.
     * If the action requires it, closes the chat before invoking the [AssistantActionHandler].
     * Must be called on the main thread; otherwise returns [AssistantInteractionResult.NotActionable].
     */
    fun performAssistantProductAction(
        product: AssistantProductRef,
        action: AssistantProductAction,
    ): AssistantInteractionResult {
        if (!isMainThread()) {
            Logger.e(TAG, "performAssistantProductAction must be called on the main thread")
            return AssistantInteractionResult.NotActionable
        }

        return performAssistantAction(assistantController.planProductAction(product, action))
    }

    /** Closes the chat if the plan requires it, then passes the action to the handler once. */
    private fun performAssistantAction(plan: AssistantActionPlan): AssistantInteractionResult {
        val assistantAction = plan.action ?: return plan.result

        if (plan.closeChat) {
            closeAssistant()
        }

        try {
            assistantController.actionHandler?.handle(assistantAction)
        } catch (e: Exception) {
            Logger.e(TAG, "Assistant action handler failed: ${e.message}", e)
        }

        return plan.result
    }

    /** Releases the instance. Must be called on the main thread. */
    fun dispose() {
        requireInitialized()
        presentationGate.scoped {
            headlessDisposed = true
            headlessGeneration++
        }
        presentationGate.reset()
        mainScope.launch(Dispatchers.Main.immediate) {
            closeAssistant()
            assistantController.reset()
            assistantController.productBlockBuilder = null
            assistantController.actionHandler = null
            assistantController.settings = null
            ioScope.cancel()
            mainScope.cancel()
            presentationLockListener = null
        }
    }

    private fun isMainThread() = Looper.myLooper() == Looper.getMainLooper()

    private suspend fun handleCampaignIdsResponse(
        response: CampaignIdsResponse,
        pageContext: PageContext,
        activityContext: Context,
        request: InAppPresentationGate.Request,
        currentUser: SessionManager.Request,
        revision: Long,
    ) {
        if (!presentationGate.isCurrent(request)) return
        // Await restore off main rather than skip the first campaign response during startup.
        withContext(deliveryDispatcher) { visibleImpressionStore.load() }
        val activity = findOwner<Activity>(activityContext) ?: return
        val sortedByPriority = response.campaigns.sortedByDescending { it.priority ?: 0 }
        for (campaignId in sortedByPriority) {
            if (!presentationGate.isCurrent(request)) return
            val reservation = presentationGate.reserve(campaignId.campaignId, request) ?: continue
            var shown = false
            try {
                val result = getContentByCampaignId(campaignId.campaignId, pageContext, currentUser) ?: continue
                val campaign = result.data.firstOrNull() ?: continue
                val payload = campaign.payload.firstOrNull() ?: continue
                val content = payload.contents.sortedBy { it.step }.firstOrNull() ?: continue
                if (content.variables?.elements.isNullOrEmpty()) return
                campaignId.delayTime?.let { delay(it.toLong()) }
                shown = prepareAndShowBackendContent(
                    activity, content, campaign, revision,
                    reservation = reservation, contentIds = payload.contents.map { it.contentId },
                )
                if (shown) return
            } finally {
                if (!shown) presentationGate.cancel(reservation)
            }
        }
    }

    private suspend fun prepareAndShowBackendContent(
        activity: Activity,
        content: CampaignContent,
        campaign: Campaign,
        revision: Long,
        item: Item? = null,
        reservation: InAppPresentationGate.Reservation? = null,
        contentIds: List<String> = emptyList(),
        opening: ModalImpressionSession? = null,
    ): Boolean {
        fun canPresent() = GravitySDK.instance === this@GravitySDK &&
            presentationRevision.canPresent(
                revision,
                isActivityActive(activity),
                isPresentationLocked || lockPresentationByAssistant,
            )
        if (!withContext(Dispatchers.Main) { canPresent() }) return false

        val prepared = resolvedContent(content, campaign, inAppPreparation) ?: run {
            Logger.i(TAG, "In-app preparation skipped content ${content.contentId}")
            return false
        }

        return withContext(Dispatchers.Main) {
            if (!canPresent()) return@withContext false
            if (reservation != null) {
                if (activity.window?.decorView?.isShown != true) return@withContext false
                presentationGate.present(reservation, contentIds) {
                    showBackendContent(activity, prepared, campaign, item, opening)
                }
            } else {
                showBackendContent(activity, prepared, campaign, item, opening)
            }
        }
    }

    private fun isActivityActive(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (inAppPreparation == null) return true
        return if (activity is LifecycleOwner) {
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        } else {
            activity.hasWindowFocus()
        }
    }

    fun sendContentEngagement(engagement: ContentEngagement) {
        requireInitialized()
        when (engagement) {
            is ContentImpressionEngagement ->
                contentEventService.sendContentImpression(
                    engagement.content,
                    engagement.campaign,
                    false
                )

            is ContentVisibleImpressionEngagement ->
                contentEventService.sendContentVisibleImpression(
                    engagement.content,
                    engagement.campaign,
                    false
                )

            is ContentCloseEngagement ->
                contentEventService.sendContentClosed(
                    engagement.content,
                    engagement.campaign,
                    false
                )
        }
    }

    fun sendProductEngagement(engagement: ProductEngagement) {
        requireInitialized()
        when (engagement) {
            is ProductClickEngagement -> productEventService.sendProductClick(
                engagement.slot,
                engagement.content,
                engagement.campaign,
                false
            )

            is ProductVisibleImpressionEngagement ->
                productEventService.sendProductVisibleImpression(
                    engagement.slot,
                    engagement.content,
                    engagement.campaign,
                    false
                )
        }
    }

    /** Closes the visible SDK in-app with this contentId. Completion runs on the UI thread
     * after dismissal; false means no matching presentation. Inline widgets are unaffected. */
    fun dismissInApp(contentId: String, completion: (Boolean) -> Unit = {}) {
        requireInitialized()
        mainScope.launch { inAppPresentations.dismiss(contentId, completion) }
    }

    private fun registerInApp(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        reportClose: () -> Boolean = { true },
        performDismiss: (complete: (Boolean) -> Unit) -> Unit,
    ): InAppPresentation {
        var registered: WeakReference<InAppPresentation>? = null
        var shouldReportClose = false
        val presentation = InAppPresentation({ complete ->
            // Detaching a drawn opening without WRIMP can mark it abandoned.
            // Decide close analytics while its actual appearance is still observable.
            shouldReportClose = reportClose()
            performDismiss(complete)
        }) { success ->
            val presentation = registered?.get()
            inAppPresentations.remove(presentation, content.contentId)
            if (success && shouldReportClose && presentation?.replaced != true) contentEventService.sendContentClosed(content, campaign)
        }
        registered = WeakReference(presentation)
        inAppPresentations.register(
            presentation, content.contentId, campaign.payload.firstOrNull()?.campaignId,
            coversScreen = content.deliveryMethod != DeliveryMethod.SNACK_BAR,
        ) { host.isShowing }
        return presentation
    }

    suspend fun getContentByCampaignId(
        campaignId: String,
        pageContext: PageContext,
    ): ContentResponse? = getContentByCampaignId(campaignId, pageContext, sessions.snapshot())

    /**
     * Same request with recommendation [rules], sent in this request's `data[].rules`.
     * Null sends no `rules` key, exactly like the overload without rules; an empty list sends `[]`.
     */
    suspend fun getContentByCampaignId(
        campaignId: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): ContentResponse? = getContentByCampaignId(campaignId, pageContext, sessions.snapshot(), rules)

    private suspend fun getContentByCampaignId(
        campaignId: String,
        pageContext: PageContext,
        currentUser: SessionManager.Request,
        rules: List<RtRule>? = null,
    ): ContentResponse? {
        return getContentByCampaignIdWithDetails(campaignId, pageContext, currentUser, rules = rules)?.data
    }

    /**
     * Same as [getContentByCampaignId], plus the raw JSON of the same response,
     * for rendering the content yourself. Does not show anything. delayTime is always 0.
     */
    suspend fun getContentByCampaignIdWithDetails(
        campaignId: String,
        pageContext: PageContext,
    ): GravityDataResponse<ContentResponse>? =
        getContentByCampaignIdWithDetails(campaignId, pageContext, sessions.snapshot())

    /**
     * Same request with recommendation [rules], sent in this request's `data[].rules`.
     * Null sends no `rules` key, exactly like the overload without rules; an empty list sends `[]`.
     */
    suspend fun getContentByCampaignIdWithDetails(
        campaignId: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): GravityDataResponse<ContentResponse>? =
        getContentByCampaignIdWithDetails(campaignId, pageContext, sessions.snapshot(), rules = rules)

    private suspend fun getContentByCampaignIdWithDetails(
        campaignId: String,
        pageContext: PageContext,
        currentUser: SessionManager.Request,
        requestOptions: Options = options,
        requestContentSettings: ContentSettings = contentSettings,
        notifyContentLoaded: Boolean = true,
        rules: List<RtRule>? = null,
    ): GravityDataResponse<ContentResponse>? {
        requireInitialized()
        val response = repository.chooseByCampaignIdWithDetails(
            campaignId = campaignId,
            options = requestOptions,
            contentSettings = requestContentSettings,
            identity = currentUser,
            pageContext = pageContext,
            rules = rules,
        ) ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(currentUser)) return@scoped null
            if (notifyContentLoaded) sendContentLoaded(response.data)
            response
        }
    }

    suspend fun getContentByGroupSelector(
        groupSelector: String,
        pageContext: PageContext,
    ): ContentResponse? = getContentByGroupSelector(groupSelector, pageContext, rules = null)

    /**
     * Same request with recommendation [rules], sent in this request's `data[].rules`.
     * Null sends no `rules` key, exactly like the overload without rules; an empty list sends `[]`.
     */
    suspend fun getContentByGroupSelector(
        groupSelector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): ContentResponse? {
        requireInitialized()
        val identity = sessions.snapshot()
        val response = repository.chooseByGroup(
            group = groupSelector,
            options = options,
            contentSettings = contentSettings,
            identity = identity,
            pageContext = pageContext,
            rules = rules,
        ) ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(identity)) return@scoped null
            sendContentLoaded(response)
            response
        }
    }

    private fun sendContentLoaded(response: ContentResponse, delayTime: Int = 0) {
        for (campaign in response.data) {
            for (payload in campaign.payload) {
                for (content in payload.contents) {
                    contentEventService.sendContentLoaded(content, campaign, delayTime = delayTime)
                }
            }
        }
    }

    internal fun getInlineViewCache(selector: String, pageContext: PageContext): InlineViewCache? {
        return inlineViewCache.get(selector, pageContext)
    }

    internal fun putInlineViewCache(
        selector: String,
        pageContext: PageContext,
        cache: InlineViewCache,
        identity: SessionManager.Request,
    ) = presentationGate.scoped {
        if (sessions.isCurrent(identity)) inlineViewCache.put(selector, pageContext, cache)
    }

    internal fun updateInlineViewScrollPosition(
        selector: String,
        pageContext: PageContext,
        scrollPosition: ScrollPosition,
    ) {
        inlineViewCache.updateScrollPosition(selector, pageContext, scrollPosition)
    }

    fun resetInlineViewCache(selector: String, pageContext: PageContext) {
        requireInitialized()
        inlineViewCache.remove(selector, pageContext)
    }

    internal fun getInlineListViewCache(
        groupSelector: String,
        pageContext: PageContext,
    ): InlineViewCache? {
        return inlineListViewCache.get(groupSelector, pageContext)
    }

    internal fun putInlineListViewCache(
        groupSelector: String,
        pageContext: PageContext,
        cache: InlineViewCache,
        identity: SessionManager.Request,
    ) = presentationGate.scoped {
        if (sessions.isCurrent(identity)) inlineListViewCache.put(groupSelector, pageContext, cache)
    }

    internal fun updateInlineListViewScrollPosition(
        groupSelector: String,
        pageContext: PageContext,
        scrollPosition: ScrollPosition,
    ) {
        inlineListViewCache.updateScrollPosition(groupSelector, pageContext, scrollPosition)
    }

    fun resetInlineListViewCache(groupSelector: String, pageContext: PageContext) {
        requireInitialized()
        inlineListViewCache.remove(groupSelector, pageContext)
    }

    private fun trackEngagementEvent(action: Action, events: List<Event>?) {
        if (action == Action.UNKNOWN) return
        events?.find { it.type == action }?.let { event ->
            ioScope.launch {
                try {
                    repository.trackEngagementEvent(event.urls)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun showBackendContent(
        activity: Activity,
        content: CampaignContent,
        campaign: Campaign,
        item: Item? = null,
        opening: ModalImpressionSession? = null,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed || activity.window?.decorView !is ViewGroup) return false
        // A live window outlasts the gate timeout or WRIMP acknowledgement. Shared
        // openings may advance to another step, but never mount the same content twice.
        if (inAppPresentations.contains(content.contentId) ||
            (opening == null && campaign.payload.firstOrNull()?.campaignId?.let {
                inAppPresentations.containsCampaign(it)
            } == true)) return false
        // One in-app at a time: a new snackbar is skipped while any SDK in-app is open,
        // a new modal, fullscreen or bottom sheet while another one of those is open.
        // A visible snackbar does not block them, and next steps are still shown.
        if (opening == null && (if (content.deliveryMethod == DeliveryMethod.SNACK_BAR) {
                inAppPresentations.containsAny()
            } else {
                inAppPresentations.containsScreenCover()
            })) {
            Logger.i(TAG, "In-app already open, skipped content ${content.contentId}")
            return false
        }
        val impression = opening ?: modalImpression(content, campaign)
        val host = InAppHost(activity)
        when (content.deliveryMethod) {
            DeliveryMethod.MODAL -> showModal(host, content, campaign, item, impression)
            DeliveryMethod.BOTTOM_SHEET -> showBottomSheet(host, content, campaign, item, impression)
            DeliveryMethod.FULL_SCREEN -> showFullScreen(host, content, campaign, item, impression)
            DeliveryMethod.SNACK_BAR -> {
                if (content.templateSystemName == null || content.templateSystemName == TemplateSystemName.UNKNOWN || content.variables?.frameUI == null) return false
                showSnackbar(host, content, campaign, impression)
            }
            DeliveryMethod.INLINE, DeliveryMethod.UNKNOWN -> return false
        }
        return true
    }

    private fun showModal(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        item: Item?,
        opening: ModalImpressionSession,
    ) {
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned }) { complete ->
            opening.explicitClose()
            val attached = dismissController.listener != null
            dismissController.dismiss()
            complete(attached)
        }
        fun dismiss() {
            presentation.close()
        }
        fun replace() {
            presentation.replaced = true
            presentation.close()
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            Dialog(onDismissRequest = ::dismiss) {
                HostRemovalObserver(::dismiss)
                GravityModalContent(
                    content,
                    campaign,
                    onClickCallback = { onClickModel ->
                        onClickHandler(
                            onClickModel,
                            content,
                            campaign,
                            host.context,
                            ::dismiss,
                            opening,
                            ::replace,
                        )
                    },
                    item,
                )
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun showBottomSheet(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        item: Item? = null,
        opening: ModalImpressionSession,
    ) {
        val frameUI = content.variables?.frameUI
        val container = frameUI?.container
        val cornerRadius = container?.style?.cornerRadius ?: 0.0

        val dismissController = DismissController()
        var requestClose: (((Boolean) -> Unit) -> Unit)? = null
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned }) { complete ->
            opening.explicitClose()
            if (dismissController.listener == null) complete(false)
            else if (opening.isAbandoned) { dismissController.dismiss(); complete(true) }
            else {
                val close = requestClose
                if (close != null) close(complete)
                else { dismissController.dismiss(); complete(true) }
            }
        }
        fun dismiss() {
            presentation.close()
        }
        fun replace() {
            presentation.replaced = true
            presentation.close()
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val topInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
            val scope = rememberCoroutineScope()
            requestClose = { complete ->
                scope.launch { state.hide() }.invokeOnCompletion {
                    val attached = dismissController.listener != null
                    dismissController.dismiss()
                    complete(attached)
                }
            }
            ModalBottomSheet(
                modifier = Modifier.conditional(content.hasProductsGrid()) {
                    windowInsetsPadding(topInsets)
                },
                onDismissRequest = ::dismiss,
                shape = RoundedCornerShape(
                    topStart = cornerRadius.dp, topEnd = cornerRadius.dp
                ),
                containerColor = container?.style?.backgroundColor
                    ?: BottomSheetDefaults.ContainerColor,
                dragHandle = null,
                sheetState = state,
            ) {
                HostRemovalObserver(::dismiss)
                GravityBottomSheetContent(
                    content,
                    campaign,
                    onClickCallback = { onClickModel ->
                        onClickHandler(
                            onClickModel,
                            content,
                            campaign,
                            host.context,
                            dismissCallback = ::dismiss,
                            opening = opening,
                            replaceCallback = ::replace,
                        )
                    },
                    item,
                )
            }
        }
    }

    private fun showFullScreen(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        item: Item?,
        opening: ModalImpressionSession,
    ) {
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned }) { complete ->
            opening.explicitClose()
            val attached = dismissController.listener != null
            dismissController.dismiss()
            complete(attached)
        }
        fun dismiss() {
            presentation.close()
        }
        fun replace() {
            presentation.replaced = true
            presentation.close()
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            GravityFullScreenContent(
                content,
                campaign,
                onClickCallback = { onClickModel ->
                    onClickHandler(
                        onClickModel,
                        content,
                        campaign,
                        host.context,
                        ::dismiss,
                        opening,
                        ::replace,
                    )
                },
                item,
            )
        }
    }

    private fun showSnackbar(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        opening: ModalImpressionSession,
    ) {
        val template = content.templateSystemName
        if (template == null || template == TemplateSystemName.UNKNOWN) return

        val originalIdentity = sessions.snapshot()
        var appeared = false
        fun isCurrent() = GravitySDK.instance === this && sessions.isCurrent(originalIdentity) && !opening.isAbandoned
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { appeared }) { complete ->
            opening.explicitClose()
            val attached = dismissController.listener != null
            dismissController.dismiss()
            if (attached && !appeared) presentationGate.closed(content.contentId)
            complete(attached)
        }
        fun dismiss() {
            presentation.close()
        }
        fun replace() {
            presentation.replaced = true
            presentation.close()
        }

        val onClickCallback = { onClickModel: OnClickModel ->
            onClickHandler(
                onClickModel,
                content,
                campaign,
                host.context,
                ::dismiss,
                opening,
                ::replace,
            )
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background {}; presentation.close() },
        ) {
            val snackbarHostState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            LaunchedEffect(content) {
                scope.launch {
                    snackbarHostState.showSnackbar("")
                    dismiss()
                }
            }
            Column(
                modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Bottom,
            ) {
                SnackbarHost(
                    hostState = snackbarHostState,
                ) { _ ->
                    SnackbarVisibilityDetector(
                        isCurrent = ::isCurrent,
                        onAppear = {
                            if (!appeared && isCurrent()) {
                                appeared = true
                                contentEventService.sendContentImpression(content, campaign)
                            }
                        },
                        onVisible = {
                            if (isCurrent() && content.variables?.onVisibleImpression?.action != Action.UNKNOWN) opening.contentFrame(active = true)
                        },
                    ) {
                        when (template) {
                            TemplateSystemName.SNACKBAR_1 -> GravitySnackbarContent1(
                                content,
                                campaign,
                                onClickCallback
                            )

                            TemplateSystemName.SNACKBAR_2 -> GravitySnackbarContent2(
                                content,
                                campaign,
                                onClickCallback
                            )

                            else -> {}
                        }
                    }
                }
            }

        }
    }

    internal fun onClickHandler(
        onClickModel: OnClickModel,
        content: CampaignContent,
        campaign: Campaign,
        context: Context,
        dismissCallback: (() -> Unit)? = null,
        opening: ModalImpressionSession? = null,
        replaceCallback: (() -> Unit)? = null,
    ) {
        val action = onClickModel.action

        val closeTrackedByDismissal = dismissCallback != null &&
            action == Action.CLOSE && content.variables?.onClose?.action == Action.CLOSE
        if (!closeTrackedByDismissal) trackEngagementEvent(action, content.events)

        if (action != Action.CLOSE && (action != Action.OPEN_STEP || opening == null) && onClickModel.closeOnClick) {
            dismissCallback?.invoke()
        }

        when (action) {
            Action.COPY -> {
                val textToCopy = onClickModel.copyData ?: return
                val clipboard =
                    context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("", textToCopy)
                clipboard.setPrimaryClip(clip)

                callbackTrackingEvent(
                    CopyEvent(textToCopy, content, campaign)
                )
            }

            Action.CLOSE -> dismissCallback?.invoke()

            Action.CANCEL -> {
                dismissCallback?.invoke()

                callbackTrackingEvent(
                    CancelEvent(content, campaign)
                )
            }

            Action.FOLLOW_URL -> {
                val url = onClickModel.url ?: return
                val type = onClickModel.type ?: return

                callbackTrackingEvent(
                    FollowUrlEvent(url, type, content, campaign)
                )
            }

            Action.FOLLOW_DEEPLINK -> {
                val deeplink = onClickModel.deeplink ?: return

                callbackTrackingEvent(
                    FollowDeeplinkEvent(deeplink, content, campaign)
                )
            }

            Action.REQUEST_PUSH -> {
                val intent = Intent().apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        this.action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    } else {
                        this.action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)

                callbackTrackingEvent(
                    RequestPushEvent(content, campaign)
                )
            }

            Action.OPEN_STEP -> {
                fun closeOldStep() {
                    if (opening != null && onClickModel.closeOnClick) dismissCallback?.invoke()
                }
                val nextStep = onClickModel.step ?: run { closeOldStep(); return }
                val itemId = onClickModel.itemId
                val item = if (itemId != null) content.items?.find { it.id == itemId } else null
                val targetContent =
                    campaign.payload.firstOrNull()?.contents?.find { it.step == nextStep }
                        ?: run { closeOldStep(); return }

                val activity = findOwner<Activity>(context) ?: run { closeOldStep(); return }

                val revision = presentationRevision.current
                ioScope.launch {
                    var shown = false
                    try {
                        shown = prepareAndShowBackendContent(activity, targetContent, campaign, revision, item, opening = opening)
                    } finally {
                        if (opening != null) {
                            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                                // As on Flutter, the next step replaces the current one whatever
                                // closeOnClick says; the shared opening keeps it one showing.
                                if (shown) (replaceCallback ?: dismissCallback)?.invoke() else closeOldStep()
                            }
                        }
                    }
                }
            }

            else -> {}
        }
    }

    internal fun callbackTrackingEvent(event: TrackingEvent) {
        mainScope.launch {
            gravityEventCallback.invoke(event)
        }
    }

    /** A native dialog can disappear without Compose invoking onDismissRequest. */
    @Composable
    private fun HostRemovalObserver(onRemoved: () -> Unit) {
        val view = LocalView.current
        val state = LocalOverlayRemovalState.current ?: return
        DisposableEffect(view, state) {
            state.generation++
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    val generation = state.generation
                    Handler(Looper.getMainLooper()).post {
                        // Disposing/recreating a window as part of host reattachment or a
                        // configuration recreation must not turn a kept presentation into a close.
                        if (generation == state.generation && !view.isAttachedToWindow && !state.retired &&
                            !state.activity.isChangingConfigurations) onRemoved()
                    }
                }
            }
            view.addOnAttachStateChangeListener(listener)
            onDispose {
                view.removeOnAttachStateChangeListener(listener)
            }
        }
    }

    private fun showOverlay(
        host: InAppHost,
        dismissController: DismissController = DismissController(),
        onBack: () -> Unit,
        onExternalRemoval: () -> Unit = {},
        opening: ModalImpressionSession? = null,
        onAbandoned: () -> Unit = {},
        onBackground: () -> Unit = {},
        onDetach: (() -> Unit)? = null,
        content: @Composable () -> Unit,
    ) {
        val fontResId = uiSettings?.fontResId
        // Per showing, not per Activity: a configuration recreation remounts the same presentation.
        val analytics = PresentationAnalytics()
        val handler = Handler(Looper.getMainLooper())
        var mountGeneration = 0
        var currentRemovalState: OverlayRemovalState? = null
        var released = false
        var recreation: HostRecreation? = null
        var watcher: Application.ActivityLifecycleCallbacks? = null
        val initial = requireNotNull(host.activity)
        val application = initial.application

        fun stopRecreation() {
            recreation?.let { handler.removeCallbacks(it.timeout) }
            recreation = null
        }
        fun release() {
            if (released) return
            released = true
            stopRecreation()
            watcher?.let { application?.unregisterActivityLifecycleCallbacks(it) }
            watcher = null
            host.recreating = false
            opening?.detach(onAbandoned)
        }
        // The old Activity has no recreated successor: that is a permanent host removal.
        fun recreationLost() {
            stopRecreation()
            host.recreating = false
            onExternalRemoval()
            release()
        }

        val mount: (Activity) -> Unit = mount@{ activity ->
            val decorView = activity.window?.decorView as? ViewGroup ?: run { recreationLost(); return@mount }
            val mountId = ++mountGeneration
            host.moveTo(activity)
            val removalState = OverlayRemovalState(activity)
            currentRemovalState = removalState
            if (mountId > 1) analytics.remounted()
            val view = ComposeView(activity).apply {
                setContent {
                    val font = remember(fontResId) {
                        if (fontResId != null) FontFamily(Font(fontResId)) else FontFamily.Default
                    }
                    BackHandler { onBack.invoke() }
                    CompositionLocalProvider(
                        LocalAppFont provides font,
                        LocalModalImpression provides opening,
                        LocalOverlayRemovalState provides removalState,
                        LocalPresentationAnalytics provides analytics,
                    ) {
                        content()
                    }
                }
                z = (decorView.children.maxOfOrNull { it.z } ?: 0f) + 1
                // A recreated host may install its content after onStart; Compose still needs owners.
                if (decorView.findViewTreeLifecycleOwner() == null) (activity as? LifecycleOwner)?.let { setViewTreeLifecycleOwner(it) }
                if (decorView.findViewTreeSavedStateRegistryOwner() == null) (activity as? SavedStateRegistryOwner)?.let { setViewTreeSavedStateRegistryOwner(it) }
                if (decorView.findViewTreeViewModelStoreOwner() == null) (activity as? ViewModelStoreOwner)?.let { setViewTreeViewModelStoreOwner(it) }
                if (decorView.findViewTreeOnBackPressedDispatcherOwner() == null) (activity as? OnBackPressedDispatcherOwner)?.let { setViewTreeOnBackPressedDispatcherOwner(it) }
            }
            if (opening != null) {
                val owner = activity as? LifecycleOwner
                val observer = LifecycleEventObserver { _, event ->
                    // A configuration recreation is the same showing, not an app switch.
                    if (event == Lifecycle.Event.ON_STOP && !activity.isChangingConfigurations) onBackground()
                    if (event == Lifecycle.Event.ON_DESTROY && !activity.isChangingConfigurations) onExternalRemoval()
                }
                owner?.lifecycle?.addObserver(observer)
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    private var detached = false
                    override fun onViewAttachedToWindow(v: View) { removalState.generation++ }
                    override fun onViewDetachedFromWindow(v: View) {
                        removalState.generation++
                        // A host may reparent the overlay in this UI turn. Close only
                        // when it remains gone, before detach can abandon a drawn opening.
                        handler.post {
                            if (detached || view.isAttachedToWindow) return@post
                            detached = true
                            owner?.lifecycle?.removeObserver(observer)
                            // The recreated Activity owns (or is about to own) this showing.
                            if (removalState.retired || mountId != mountGeneration) return@post
                            if (!activity.isChangingConfigurations) onExternalRemoval()
                            release()
                        }
                    }
                })
            }

            if (onDetach != null) {
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit

                    override fun onViewDetachedFromWindow(v: View) {
                        v.removeOnAttachStateChangeListener(this)
                        onDetach()
                    }
                })
            }

            dismissController.listener = {
                (view.parent as? ViewGroup)?.removeView(view)
                dismissController.dispose()
                // Closed while waiting for the recreated Activity: nothing will detach later.
                if (recreation != null) release()
            }
            decorView.addView(
                view, 0, MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        }

        if (opening == null) { mount(initial); return }
        opening.attach()
        mount(initial)
        if (application == null || released) return
        // Follows this showing from a configuration-destroyed Activity to its recreated instance.
        watcher = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                val waiting = recreation
                if (waiting == null) {
                    if (released || activity !== host.activity || !activity.isChangingConfigurations ||
                        dismissController.listener == null) return
                    currentRemovalState?.retired = true
                    host.recreating = true
                    val next = HostRecreation(activity.javaClass, activity.taskId) { recreationLost() }
                    recreation = next
                    handler.postDelayed(next.timeout, RECREATION_TIMEOUT_MILLIS)
                } else if (activity === waiting.successor) {
                    waiting.successor = null
                    // A successor destroyed by another configuration change is replaced by a newer one.
                    if (!activity.isChangingConfigurations) recreationLost()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                val waiting = recreation ?: return
                if (waiting.successor == null && activity.javaClass == waiting.activityClass &&
                    activity.taskId == waiting.taskId) waiting.successor = activity
            }
            override fun onActivityStarted(activity: Activity) {
                val waiting = recreation ?: return
                if (activity !== waiting.successor) return
                handler.removeCallbacks(waiting.timeout)
                recreation = null
                if (dismissController.listener == null) { release(); return }
                mount(activity)
            }
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        // Registered for the showing's lifetime; release() removes it on the final close.
        watcher?.let(application::registerActivityLifecycleCallbacks)
    }

    private inline fun <reified T> findOwner(context: Context): T? {
        var innerContext = context
        while (innerContext is ContextWrapper) {
            if (innerContext is T) {
                return innerContext
            }
            innerContext = innerContext.baseContext
        }
        return null
    }
}

internal class DismissController {
    var listener: (() -> Unit)? = null

    fun dismiss() {
        listener?.invoke()
    }

    fun dispose() {
        listener = null
    }
}

internal val LocalAppFont = compositionLocalOf<FontFamily> {
    FontFamily.Default
}

internal val LocalScrollProvider = compositionLocalOf<ScrollProvider?> {
    null
}

/** UI-thread state shared by one overlay mount and its native dialog window. */
private class OverlayRemovalState(val activity: Activity) {
    var generation = 0
    /** Set when the Activity is destroyed for a configuration change; its windows go silently. */
    var retired = false
}

/** The Activity showing one SDK presentation; it changes only across configuration recreation. */
private class InAppHost(activity: Activity) {
    private var reference = WeakReference(activity)
    private val application: Context = activity.applicationContext
    /** Between a configuration destroy and the recreated Activity, the showing stays open. */
    var recreating = false
    val activity: Activity? get() = reference.get()
    /** Click handlers and remounts resolve the current Activity at use time. */
    val context: Context get() = reference.get() ?: application
    val isShowing: Boolean get() = recreating || reference.get()?.isDestroyed == false
    fun moveTo(activity: Activity) {
        reference = WeakReference(activity)
        recreating = false
    }
}

private class HostRecreation(val activityClass: Class<out Activity>, val taskId: Int, lost: () -> Unit) {
    var successor: Activity? = null
    val timeout = Runnable(lost)
}

private const val RECREATION_TIMEOUT_MILLIS = 10_000L
private val LocalOverlayRemovalState = compositionLocalOf<OverlayRemovalState?> { null }
