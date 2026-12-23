package ai.gravityfield.gravity_sdk

import ai.gravityfield.gravity_sdk.forms.*
import ai.gravityfield.gravity_sdk.ui.gravity_elements.LocalFormSession
import ai.gravityfield.gravity_sdk.ui.gravity_elements.LocalFormOwner
import ai.gravityfield.gravity_sdk.ui.FormWindow
import ai.gravityfield.gravity_sdk.ui.registerInlineVisibleImpressions
import ai.gravityfield.gravity_sdk.ui.preparingInlineVisibility
import androidx.compose.ui.window.DialogProperties


import ai.gravityfield.gravity_sdk.outbox.EventDeliveryContext
import ai.gravityfield.gravity_sdk.outbox.EventSubmission
import ai.gravityfield.gravity_sdk.utils.resolveStep
import ai.gravityfield.gravity_sdk.session.SessionManager
import ai.gravityfield.gravity_sdk.prefs.Prefs
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.Action
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CancelEvent
import ai.gravityfield.gravity_sdk.models.ContentClickEngagement
import ai.gravityfield.gravity_sdk.models.ContentCloseEngagement
import ai.gravityfield.gravity_sdk.models.ContentEngagement
import ai.gravityfield.gravity_sdk.models.ContentLoadEvent
import ai.gravityfield.gravity_sdk.models.ContentImpressionEngagement
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.models.ContentSettings
import ai.gravityfield.gravity_sdk.models.ContentVisibleImpressionEngagement
import ai.gravityfield.gravity_sdk.models.CopyEvent
import ai.gravityfield.gravity_sdk.models.ContextType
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
import ai.gravityfield.gravity_sdk.models.Slot
import ai.gravityfield.gravity_sdk.models.TemplateSystemName
import ai.gravityfield.gravity_sdk.models.TrackingEvent
import ai.gravityfield.gravity_sdk.models.TriggerEvent
import ai.gravityfield.gravity_sdk.models.UISettings
import ai.gravityfield.gravity_sdk.models.User
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCacheStore
import ai.gravityfield.gravity_sdk.models.internal.ScrollPosition
import ai.gravityfield.gravity_sdk.models.internal.ScrollProvider
import ai.gravityfield.gravity_sdk.network.selectRequestedVariation
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.network.CampaignIdsResponse
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.network.EngagementTransport
import ai.gravityfield.gravity_sdk.network.GravityRepository
import ai.gravityfield.gravity_sdk.ui.gravityDragHandleSlot
import ai.gravityfield.gravity_sdk.ui.GravityBottomSheetContent
import ai.gravityfield.gravity_sdk.ui.GravityFullScreenContent
import ai.gravityfield.gravity_sdk.ui.GravityModalContent
import ai.gravityfield.gravity_sdk.utils.hasRenderableTooltipElements
import ai.gravityfield.gravity_sdk.utils.hasRenderableInAppElements
import ai.gravityfield.gravity_sdk.utils.hasInAppElementsBeforePreparation
import ai.gravityfield.gravity_sdk.utils.isEmptyOnPurpose
import ai.gravityfield.gravity_sdk.ui.AnchorRegistration
import ai.gravityfield.gravity_sdk.ui.AnchorRegistry
import ai.gravityfield.gravity_sdk.ui.TooltipOverlay
import ai.gravityfield.gravity_sdk.ui.SnackbarVisibilityDetector
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent1
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarContent2
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarOverlay
import ai.gravityfield.gravity_sdk.ui.GravitySnackbarOverlayState
import ai.gravityfield.gravity_sdk.ui.GRAVITY_OVERLAY_TAG
import ai.gravityfield.gravity_sdk.ui.snackbarTopOffsetPx
import ai.gravityfield.gravity_sdk.ui.hasProductsGrid
import ai.gravityfield.gravity_sdk.ui.hasWebView
import ai.gravityfield.gravity_sdk.ui.snackbarDurationMillis
import ai.gravityfield.gravity_sdk.ui.showGravitySnackbar
import ai.gravityfield.gravity_sdk.ui.LocalModalImpression
import ai.gravityfield.gravity_sdk.ui.LocalPresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.PresentationAnalytics
import ai.gravityfield.gravity_sdk.ui.product_view_builder.ProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import ai.gravityfield.gravity_sdk.utils.DeviceUtils
import ai.gravityfield.gravity_sdk.utils.InAppPresentation
import ai.gravityfield.gravity_sdk.utils.InAppPresentationGate
import ai.gravityfield.gravity_sdk.utils.InAppPresentationRegistry
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.gravity_sdk.utils.SdkConfiguration
import ai.gravityfield.gravity_sdk.utils.SdkConfigurationSnapshot
import ai.gravityfield.gravity_sdk.utils.awaitAutomaticPresentationDelay
import ai.gravityfield.gravity_sdk.utils.isAutomaticContentFresh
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
import android.app.ActivityManager
import android.app.Application
import android.os.Bundle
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
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import ai.gravityfield.gravity_sdk.ui.rememberPresentationSheetState
import ai.gravityfield.gravity_sdk.ui.InAppPresentationState
import ai.gravityfield.gravity_sdk.ui.LocalInAppPresentationState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalAccessibilityManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import ai.gravityfield.gravity_sdk.outbox.EventOutbox
import ai.gravityfield.gravity_sdk.outbox.EventQueueProcess
import ai.gravityfield.gravity_sdk.outbox.FileEventQueueStore
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

typealias ProductFilter = (Slot) -> Boolean
typealias GravityEventCallback = (TrackingEvent) -> Unit
/** Receives the content of a campaign the app renders itself (headless mode). */
typealias GravityContentCallback = (GravityDataResponse<ContentResponse>) -> Unit

class GravitySDK private constructor(
    internal val apiKey: String,
    internal val section: String,
    internal val gravityEventCallback: GravityEventCallback,
    internal val productViewBuilder: ProductViewBuilder?,
    internal val productFilter: ProductFilter?,
    internal val uiSettings: UISettings?,
    private val inAppPreparation: InAppPreparation?,
    private val context: Context?,
    private val gravityContentCallback: GravityContentCallback? = null,
) {

    companion object {
        /** A WRIMP store failure: an IOException here is a disk failure, not a network one, so it is not the cause. */
        internal fun reportVisibleImpressionStorageFailure(message: String, error: Exception) {
            Logger.e(TAG, "$message: ${error.javaClass.simpleName}", error, cause = null)
        }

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
        @Volatile private var configuredOfflineQueue = OfflineQueueSettings()
        /** Tests: the foreground state [initialize] gives the queue, instead of the process importance. */
        @Volatile internal var initialForegroundForTests: Boolean? = null
        /** Tests: the name of this process, instead of the one Android gives ([EventQueueProcess]). */
        @Volatile internal var processNameForTests: String? = null
        private val userIdListenerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        // Queue loops belong to the process, one per queue ([EventOutbox.start]), not to an SDK
        // instance: a repeated initialize with the same key keeps the loop and its send.
        private val eventQueueScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        /** UID methods are available before [initialize]; storage calls await its Context. */
        val instance: GravitySDK
            get() = _instance ?: uninitializedInstance

        /** Whether [initialize] has configured the SDK; a user-ID-only placeholder is not initialized. */
        val isInitialized: Boolean
            get() = _instance != null

        internal val initializedInstanceOrNull: GravitySDK?
            get() = _instance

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
            initializeInstance(context, apiKey, section, gravityEventCallback, null, productViewBuilder,
                productFilter, uiSettings, logLevel, inAppPreparation)
        }

        /**
         * [gravityContentCallback] is called on the main thread with the same response that
         * [trackViewNoShow], [triggerEventNoShow], [getContentBySelectorWithDetails] and
         * [getContentByCampaignIdWithDetails] return.
         */
        fun initialize(
            context: Context,
            apiKey: String,
            section: String,
            gravityEventCallback: GravityEventCallback,
            gravityContentCallback: GravityContentCallback,
            productViewBuilder: ProductViewBuilder? = null,
            productFilter: ProductFilter? = null,
            uiSettings: UISettings? = null,
            logLevel: LogLevel = LogLevel.NONE,
            inAppPreparation: InAppPreparation? = null,
        ) {
            initializeInstance(context, apiKey, section, gravityEventCallback, gravityContentCallback, productViewBuilder,
                productFilter, uiSettings, logLevel, inAppPreparation)
        }

        private fun initializeInstance(
            context: Context,
            apiKey: String,
            section: String,
            gravityEventCallback: GravityEventCallback,
            gravityContentCallback: GravityContentCallback?,
            productViewBuilder: ProductViewBuilder?,
            productFilter: ProductFilter?,
            uiSettings: UISettings?,
            logLevel: LogLevel,
            inAppPreparation: InAppPreparation?,
        ) {
            Logger.configure(logLevel)
            Prefs.initialize(context)
            DeviceUtils.initialize(context)
            val chooseRepository = GravityRepository.instance
            val replacingInstance = _instance != null
            chooseRepository.beginChooseInstanceReplacement()
            val previous = _instance
            val sdk: GravitySDK
            val inlineScope = previous?.takeIf {
                // Not the filter: a lambda created on every initialize would reload every placement.
                it.apiKey == apiKey && it.section == section
            }?.inlineContentScope ?: Any()
            try {
                GravityRepository.sessionManager.initialize(inlineScope)
                previous?.invalidateForms()
                previous?.presentationGate?.reset()
                previous?.stopDeliveryRuntime()
                previous?.stopEventQueueRuntime()
                sdk = GravitySDK(
                    apiKey,
                    section,
                    gravityEventCallback,
                    productViewBuilder,
                    productFilter,
                    uiSettings,
                    inAppPreparation,
                    context.applicationContext,
                    gravityContentCallback,
                )
                sdk.inlineContentScope = inlineScope
                // Another key or section has its own queue: the old one stops until it comes back.
                if (previous != null && previous.queueFileName != sdk.queueFileName) previous.stopEventQueueLoop()
                _instance = sdk
            } finally {
                chooseRepository.completeChooseInstanceReplacement()
            }
            sdk.startDeliveryRuntime()
            sdk.startEventQueueRuntime()
            sdk.eventOutbox.routeChanged(sdk.proxyUrl)
            // A new key or section may be what the server waited for, and entries of a key that
            // came back are due again. The same ones again change nothing for the server: a
            // pause keeps its time and step (an app may initialize in every Activity).
            if (previous == null || previous.apiKey != apiKey || previous.section != section) {
                sdk.eventOutbox.onConfigurationChanged()
            }
            initializedInstances.value = sdk
            if (replacingInstance) AnchorRegistry.instanceChanged()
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

    private val queueFileName = MessageDigest.getInstance("SHA-256")
        .digest((apiKey + "\u0000" + section).toByteArray()).joinToString("") { "%02x".format(it) }
    private val visibleImpressionStore by lazy {
        VisibleImpressionStore.open(
            key = applicationContext.packageName + ":" + queueFileName,
            file = { File(applicationContext.noBackupFilesDir, "gravity-wrimp/$queueFileName.json") },
            onCorrupt = { Logger.e(TAG, "Discarding unreadable WRIMP queue: ${it.message}", it, sendToBack = false) },
        )
    }
    // Resolve noBackupFilesDir off the main thread only: Android may create that directory.
    private fun eventQueueFile() = File(applicationContext.noBackupFilesDir, "gravity-events/$queueFileName.json")
    // A6 (decision В1): only the app's main process owns the queue; another one sends online only.
    private val ownsEventQueue by lazy {
        EventQueueProcess.isMain(applicationContext) {
            processNameForTests ?: EventQueueProcess.currentProcessName(applicationContext)
        }
    }
    internal val eventOutbox by lazy {
        EventOutbox.open(applicationContext.applicationInfo.dataDir + ":" + queueFileName) {
            EventOutbox(
                FileEventQueueStore(fileProvider = ::eventQueueFile,
                    maxAgeMillis = { configuredOfflineQueue.maxAgeMillis }),
                settings = { configuredOfflineQueue },
                send = { repository.sendQueuedEvent(it, apiKey) },
                withIdentity = { entry, action ->
                    sessions.withEventIdentity(entry.identityLifetime, entry.identityProcess, entry.identityVersion, action)
                },
                replay = { entry, resolve -> repository.sendDeferredEvent(entry, apiKey, resolve) },
                onReport = { repository.reportEventQueue(it) },
                // Runs in deep sleep too: a pause begun before the screen went off goes on from
                // where it was (row 18), not from where nanoTime stopped.
                retryClock = { SystemClock.elapsedRealtime() },
                ownsQueue = ownsEventQueue,
            )
        }
    }
    private val startedEventQueueActivities = java.util.Collections.newSetFromMap(
        java.util.IdentityHashMap<Activity, Boolean>(),
    )
    // The queue is in the foreground while an Activity is started (row 18). A move between two
    // Activities keeps one started, so it neither ends a pause nor wakes the queue.
    //
    // An Activity started before this SDK instance registered (the app was visible at initialize)
    // sent no start here. It joins the set on its next pause or resume, which only a started
    // Activity gets: one opened over it pauses it, and when a translucent one closes over it, it
    // resumes before that one stops, so the stop does not leave the set empty.
    private val foregroundCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) = started(activity)
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) = started(activity)
        override fun onActivityPaused(activity: Activity) = started(activity)
        override fun onActivityStopped(activity: Activity) {
            val last = synchronized(startedEventQueueActivities) {
                startedEventQueueActivities.remove(activity)
                // An Activity this instance never saw started may stop too: the set is empty all
                // the same. A rotation starts the new Activity at once.
                startedEventQueueActivities.isEmpty() && !activity.isChangingConfigurations
            }
            if (last) eventOutbox.setForeground(false)
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}

        private fun started(activity: Activity) {
            val first = synchronized(startedEventQueueActivities) {
                val wasEmpty = startedEventQueueActivities.isEmpty()
                startedEventQueueActivities.add(activity) && wasEmpty
            }
            if (first) eventOutbox.setForeground(true)
        }
    }

    /**
     * Whether the app is visible now: an Activity started before [initialize] sent no callback here.
     * A process started for an FCM message or running a foreground service also counts as visible
     * (its importance is at most [ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE]), so
     * the queue runs its timers until the first Activity stops.
     */
    private fun initiallyForeground(): Boolean {
        initialForegroundForTests?.let { return it }
        return try {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        } catch (_: Exception) { true }
    }
    private fun startEventQueueRuntime() {
        // Outside the main process there is no queue to run: no loop, no foreground tracking.
        if (!ownsEventQueue) return
        (applicationContext as? Application)?.registerActivityLifecycleCallbacks(foregroundCallbacks)
        eventOutbox.setForeground(initiallyForeground())
        eventOutbox.start(eventQueueScope)
    }
    /** Stops this instance's foreground tracking; the queue loop is the process's and goes on. */
    private fun stopEventQueueRuntime() {
        (applicationContext as? Application)?.unregisterActivityLifecycleCallbacks(foregroundCallbacks)
        synchronized(startedEventQueueActivities) { startedEventQueueActivities.clear() }
    }
    private fun stopEventQueueLoop() {
        if (ownsEventQueue) eventOutbox.stop()
    }
    internal fun wakeEventQueue() { eventOutbox.onRequestSucceeded() }

    /**
     * Settings of the offline `/event` queue. Process-wide, including before and across
     * [initialize]; a change wakes the queue and ends only a network pause.
     *
     * Delivery is at least once: when the answer to a sent event is lost (a timeout or a dropped
     * connection after the server got the request) or the queue file cannot be updated after a
     * delivery, the event may be sent again, so the server can see a duplicate.
     *
     * The queue works only while the app process runs: there is no background job, and an event
     * left in the queue goes out on a later launch. While no Activity is started the queue's
     * timers stop and a delivery pass ends after one send; it goes on when the app comes back.
     *
     * Only the app's main process keeps the queue: in another process (`android:process`, such
     * as `:push`) each event gets one online attempt and is never written to disk, as with
     * `enabled = false`.
     */
    var offlineQueueSettings: OfflineQueueSettings
        get() = configuredOfflineQueue
        set(value) {
            configuredOfflineQueue = value
            _instance?.eventOutbox?.onSettingsChanged()
        }

    /**
     * Whether SDK diagnostic reports are sent to sdk-sentry. Defaults to true; may be set before
     * [initialize] and survives repeated initialization. Local logs are unaffected.
     * Reports skipped while disabled do not keep their type reserved. If reporting is disabled
     * after a report was admitted (for example, while it waits for identity), its attempt can
     * still count toward the minute limit even when transport is skipped.
     */
    var errorReportingEnabled: Boolean
        get() = SdkConfiguration.snapshot.errorReportingEnabled
        set(value) { SdkConfiguration.update { it.copy(errorReportingEnabled = value) } }

    /**
     * Retries queued /event requests for this configuration; delayed responses never present content.
     * Ends a network, server or configuration pause (their backoff keeps its step), but not a
     * `Retry-After` pause: then nothing is sent and the call returns.
     *
     * Sends go out at most 5 per second, and the call waits until the queue is empty or a send
     * fails: a full queue of 500 events takes about 100 s. In the background (no Activity
     * started) it sends one event and returns; the rest goes out when the app comes back.
     * With `enabled = false` in [offlineQueueSettings], or outside the app's main process, the
     * call returns at once. Cancelling the calling coroutine while an event is on the wire leaves
     * its answer unknown: the event stays queued and the queue waits as after a network failure.
     */
    suspend fun flushQueue() { requireInitialized(); eventOutbox.flush() }

    /**
     * Drops every event waiting in the offline queue, for good, whatever API key and section it
     * was queued under; resetUser keeps them. A response to a request already on the wire is
     * ignored and the event is not queued again.
     *
     * A pause after a server error (408, 429, 5xx) or one the server asked for with `Retry-After`
     * is not ended: an event raised after the call waits for it too. A pause after a network or
     * configuration error is. A modal WRIMP waiting for delivery stays, with its own retry: it
     * keeps the campaign from being shown again until the server confirms the impression or
     * 24 hours pass. Throws when storage refused to remove the events. Outside the app's main
     * process the call does nothing: the queue files belong to the main process.
     */
    suspend fun clearQueue() {
        requireInitialized()
        // Outside the main process the queue files are the main process's: none is touched.
        if (!ownsEventQueue) return
        var failure: Throwable? = null
        try { EventOutbox.clearAll() } catch (error: Throwable) { failure = error }
        // Even when a queue failed or the caller was cancelled: other namespaces' files still go.
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                FileEventQueueStore(::eventQueueFile).deleteOtherNamespaces(keep = EventOutbox.openFiles())
            }
        } catch (error: Exception) {
            val first = failure
            if (first == null) failure = error else first.addSuppressed(error)
        }
        failure?.let { throw it }
    }

    /**
     * Events of the current API key and section waiting in the offline queue; events queued under
     * another key or section and a modal WRIMP are not counted. Always 0 outside the app's main
     * process, which alone keeps the queue.
     */
    suspend fun getPendingDeliveries(): Int { requireInitialized(); return eventOutbox.pendingCount() }

    private fun currentIdentity(): String? = identity(GravityRepository.instance.userForRequest(user))
    private fun identity(user: User): String = user.custom?.let { "custom:$it" } ?: user.uid?.let { "uid:$it" }
        ?: VisibleImpressionStore.ANONYMOUS_IDENTITY
    internal val presentationGate = InAppPresentationGate(
        deliveryPending = { visibleImpressionStore.blocks(it, currentIdentity()) },
    )
    internal val visibleImpressionDelivery by lazy {
        VisibleImpressionDelivery(
            send = { GravityRepository.instance.trackEngagementEvent(listOf(it), apiKey, retry = false) },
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
        override fun onAvailable(network: Network) {
            resumeVisibleImpressions()
            wakeEventQueue()
        }
    }
    private fun resumeVisibleImpressions() {
        deliveryWake.trySend(Unit)
    }
    private fun startDeliveryRuntime() {
        try { connectivity.registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback) }
        catch (e: RuntimeException) { Logger.e(TAG, "Connectivity observer unavailable: ${e.javaClass.simpleName}", cause = e) }
        resumeVisibleImpressions()
        deliveryScope.launch {
            while (true) {
                // No periodic wakeups with an empty queue, including after dispose().
                if (!visibleImpressionStore.hasWork()) deliveryWake.receive()
                else withTimeoutOrNull(30_000) { deliveryWake.receive() }
                try { visibleImpressionDelivery.resume() }
                catch (e: CancellationException) { throw e }
                // Delivery failures are handled inside; what escapes is the local store.
                catch (e: Exception) { reportVisibleImpressionStorageFailure("Visible impression queue", e) }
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
            presentationGate.scoped {
                if (content.deliveryMethod in listOf(DeliveryMethod.SNACK_BAR, DeliveryMethod.TOOLTIP) && !sessions.isCurrent(originalIdentity)) false
                else contentEventService.sendModalVisibleImpression(this, content, campaign, originalUser, campaignId)
            }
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
            catch (e: Exception) { reportVisibleImpressionStorageFailure("Cannot persist visible impression", e) }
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

    /** Response age limit for NoShow and automatic content; negative values clamp to zero. */
    var staleContentTimeoutMillis: Long
        get() = synchronized(trackingSettingsLock) { contentTimeoutMillis }
        set(value) { synchronized(trackingSettingsLock) { contentTimeoutMillis = value.coerceAtLeast(0L) } }

    internal var automaticPresentationClockMillis: () -> Long = { System.nanoTime() / 1_000_000 }

    private data class AutomaticRequest(
        val gate: InAppPresentationGate.Request,
        val user: SessionManager.Request,
        val revision: Long,
        val startedAtMillis: Long,
    )

    private fun automaticRequest(pageContext: PageContext, newScreen: Boolean) = presentationGate.scoped {
        if (newScreen) presentationRevision.invalidate()
        val request = presentationGate.beginRequest(pageContext.location, newScreen)
        AutomaticRequest(request, sessions.snapshot(), presentationRevision.current, automaticPresentationClockMillis())
    }
    internal val proxyUrl: String? get() = SdkConfiguration.snapshot.proxyUrl
    internal var notificationPermissionStatus = NotificationPermissionStatus.UNKNOWN

    @Volatile
    private var isPresentationLocked = false
    internal val presentationLocked get()=isPresentationLocked
    private var presentationLockListener: ((Boolean) -> Unit)? = null

    private val repository by lazy { GravityRepository.instance }
    private val contentEventService by lazy { ContentEventService.instance }
    private val productEventService by lazy { ProductEventService.instance }

    private var inlineContentScope: Any = Any()
    private val inlineViewCache = InlineViewCacheStore { sessions.inlineVersion() }
    private val inlineListViewCache = InlineViewCacheStore { sessions.inlineVersion() }

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /**
     * Replaces the process configuration, including before and across [initialize] calls.
     * [proxyUrl] is the route of every request, queued `/event` requests included; null drops it.
     * Null [options] and [contentSettings] restore their defaults. To configure the first replay
     * of stored events, call this before [initialize].
     */
    fun setOptions(
        options: Options?,
        contentSettings: ContentSettings?,
        proxyUrl: String?,
    ) {
        SdkConfiguration.update {
            it.copy(options = options ?: Options(), contentSettings = contentSettings ?: ContentSettings(), proxyUrl = proxyUrl)
        }
        // Queued events go to the route current when they are sent: a new one may fix what the
        // server refused. Compared with the route the queue saw last, so the same proxyUrl set
        // again (e.g. in every Activity) lifts nothing.
        _instance?.eventOutbox?.let { queue ->
            if (queue.routeChanged(SdkConfiguration.snapshot.proxyUrl)) queue.onConfigurationChanged()
        }
    }

    fun setUser(userId: String, sessionId: String) {
        requireInitialized()
        presentationGate.scoped {
            val changed = user?.custom != userId || user?.ses != sessionId
            sessions.setUser(userId, sessionId)
            if (changed) invalidateUserContent()
        }
    }

    private fun invalidateUserContent() {
        mainScope.launch { AnchorRegistry.identityChanged() }
        repository.invalidateChoosePresentation()
        invalidateForms()
        presentationGate.reset()
        presentationRevision.invalidate()
        inlineViewCache.clear()
        inlineListViewCache.clear()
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
                    catch (e: Exception) { Logger.e(TAG, "User ID listener failed: ${e.javaClass.simpleName}", e) }
                }
                Unit
            }
        })
    }

    internal fun userIdentitySnapshot(): SessionManager.Request = sessions.snapshot()
    internal fun inlineUserIdentitySnapshot(): SessionManager.Request = sessions.inlineSnapshot()
    internal val inlineIdentityVersion: Long get() = sessions.inlineVersion()
    internal val inlinePlacementVersions: StateFlow<Long> get() = sessions.inlinePlacementVersions
    internal val inlinePlacementVersion: Long get() = sessions.inlinePlacementVersion()
    internal fun stillNamesDevice(identity: SessionManager.Request) = sessions.stillNamesDevice(identity)
    internal val inlineIsActive: Boolean get() = _instance === this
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
        return sdk.presentationGate.scoped {
            change().also { sdk.invalidateUserContent() }
        }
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
        repository.deferPendingAnchors()
        presentationRevision.invalidate()
        Logger.i(TAG, "Presentation lock called, presentation is now locked")
        presentationLockListener?.invoke(true)
    }

    fun unlockPresentation() {
        requireInitialized()
        isPresentationLocked = false
        AnchorRegistry.presentationUnlocked()
        Logger.i(TAG, "Presentation unlock called, presentation is now unlocked")
        presentationLockListener?.invoke(false)
    }

    fun trackView(
        pageContext: PageContext,
        activityContext: Context,
    ) {
        requireInitialized()
        AnchorRegistry.screenChanged(pageContext.location)
        val (request, currentUser, revision, startedAtMillis) = automaticRequest(pageContext, true)
        val configuration = repository.visitConfiguration(section, apiKey)
        ioScope.launch {
            try {
                val campaignIdsResponse =
                    repository.visit(pageContext, SdkConfiguration.snapshot.options, currentUser, configuration) ?: return@launch
                handleCampaignIdsResponse(campaignIdsResponse, pageContext, activityContext, request, currentUser, revision, startedAtMillis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "trackView error: ${e.javaClass.simpleName}", cause = e)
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
        val eventDelivery = repository.prepareEventDelivery()
        val raisedAt = Date()
        val (request, currentUser, revision, startedAtMillis) = automaticRequest(pageContext, false)
        ioScope.launch(EventDeliveryContext(eventDelivery)) {
            try {
                val campaignIdsResponse =
                    repository.event(events, raisedAt, pageContext, SdkConfiguration.snapshot.options, currentUser) ?: return@launch
                handleCampaignIdsResponse(campaignIdsResponse, pageContext, activityContext, request, currentUser, revision, startedAtMillis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "triggerEvent error: ${e.javaClass.simpleName}", cause = e)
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
            repository.visit(pageContext, snapshot.config.options, snapshot.identity, snapshot.visitConfiguration)
        }

    /** Same as [trackViewNoShow], tracking [events] instead of a visit. */
    suspend fun triggerEventNoShow(
        events: List<TriggerEvent>,
        pageContext: PageContext,
    ): GravityDataResponse<ContentResponse>? {
        val raisedAt = Date()
        return fetchAfterTracking(pageContext) { snapshot ->
            repository.event(events, raisedAt, pageContext, snapshot.config.options, snapshot.identity)
        }
    }

    private data class HeadlessRequest(
        val generation: Long,
        val startedAtNanos: Long,
        val identity: SessionManager.Request,
        val config: SdkConfigurationSnapshot,
        val eventDelivery: EventSubmission?,
        val visitConfiguration: GravityRepository.VisitConfiguration,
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
            val config = SdkConfiguration.snapshot
            HeadlessRequest(headlessGeneration, System.nanoTime(),
                sessions.snapshot(), config, repository.prepareEventDelivery(), repository.visitConfiguration(section, apiKey))
        }
        return withContext(Dispatchers.IO + EventDeliveryContext(snapshot.eventDelivery)) {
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
                        requestConfig = snapshot.config,
                        notifyContentLoaded = false,
                    )
                    if (!canFetchHeadless(snapshot)) return@withContext null
                    val contents = result?.data?.data?.firstOrNull()?.payload?.firstOrNull()?.contents
                    if (contents?.any { it.step == null } != true) continue
                    return@withContext presentationGate.scoped {
                        if (!canFetchHeadless(snapshot)) return@scoped null
                        val accepted = result.copy(delayTime = (id.delayTime ?: 0).coerceAtLeast(0))
                        sendContentLoaded(accepted.data, accepted.delayTime)
                        callbackContent(accepted)
                        accepted
                    }
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Headless tracking failed: ${e.javaClass.simpleName}", e)
                null
            }
        }
    }

    private fun canFetchHeadless(request: HeadlessRequest): Boolean = presentationGate.scoped {
        isFetchContentOnTrack && isHeadlessCurrent(request)
    }

    internal suspend fun launchAnchor(registration: AnchorRegistration) {
        if(isPresentationLocked) { registration.skippedByLock=true;return }
        val activity = registration.view?.context?.let { findOwner<Activity>(it) } ?: return
        val page=if(registration.deferredExplicit) registration.deferredPageContext else registration.pageContext
        registration.deferredExplicit=false;registration.deferredPageContext=null
        fetchAnchorContentOwned(WeakReference(activity), registration.selector, page, readyOwner = true, requester = registration)
    }

    /** Fetches a host-ready anchor using the shared /choose batcher. Locked requests wait for
     * unlock and visibility; this call does not wait for that deferred request or dismissal. */
    suspend fun fetchAnchorContent(activity: Activity, selector: String, pageContext: PageContext? = null) {
        fetchAnchorContentOwned(WeakReference(activity), selector, pageContext)
    }

    private suspend fun fetchAnchorContentOwned(activity: WeakReference<Activity>, selector: String, pageContext: PageContext?, readyOwner: Boolean = false, requester:AnchorRegistration?=null) {
        requireInitialized()
        val token = withContext(Dispatchers.Main) { requester ?: AnchorRegistry.get(selector) }
        if(token?.candidateOnly==true) return
        suspend fun deferForUnlock() {
            withContext(Dispatchers.Main) {
                token?.let {
                    it.ready=true;it.skippedByLock=true
                    if(!readyOwner) { it.deferredExplicit=true;it.deferredPageContext=pageContext }
                    AnchorRegistry.refresh(selector)
                }
            }
        }
        if(isPresentationLocked) { deferForUnlock();return }
        var registrationVersion = token?.version
        val screenRequest = presentationGate.passiveRequest()
        var request = screenRequest
        if (readyOwner && !withContext(Dispatchers.Main) {
            if (token?.pending == true) false else { token?.pending = true; true }
        }) return
        var attemptedIdentity = sessions.snapshot()
        var ownsTooltip=false
        val anchorRequest=Any()
        try {
            while (true) {
                val identity = sessions.snapshot()
                attemptedIdentity = identity
                if (!presentationGate.sameScreen(screenRequest)) return
                if (!presentationGate.isCurrent(request)) request = presentationGate.passiveRequest()
                fun relevant(active: Boolean = true): Boolean {
                    val host = activity.get() ?: return false
                    return GravitySDK.instance === this@GravitySDK && !headlessDisposed &&
                        !host.isFinishing && !host.isDestroyed && (!active || presentationGate.sameScreen(screenRequest)) &&
                        (token==null || !AnchorRegistry.contains(token) || token.current() && (!active || token.view?.isShown == true)) &&
                        (!active || host !is LifecycleOwner || host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                }
                if (!withContext(Dispatchers.Main) { relevant() }) return
                registrationVersion = withContext(Dispatchers.Main) {
                    AnchorRegistry.beginRequest(anchorRequest,token)
                    if (readyOwner && token != null) {
                        token.requestedIdentity = identity
                        token.requestedSdk = WeakReference(this@GravitySDK)
                    }
                    token?.version
                }
                val context = pageContext
                    ?: PageContext(ContextType.OTHER, emptyList(), "")
                val config = SdkConfiguration.snapshot
                val response = repository.chooseBySelector(selector, config.options, config.contentSettings, identity, context, presentation = true, anchor = true)
                if (!withContext(Dispatchers.Main) { relevant() }) return
                if (!sessions.isCurrent(identity)) {
                    if(token!=null && !token.current()) return
                    continue
                }
                if(isPresentationLocked) { deferForUnlock();return }
                val selection = response?.data?.asSequence()?.flatMap { candidate ->
                    candidate.payload.asSequence().map { candidate to it }
                }?.firstOrNull { (_, variation) ->
                    variation.contents.firstOrNull { it.step == null }?.let {
                        it.hasInAppElementsBeforePreparation(inAppPreparation != null) && it.deliveryMethod !in listOf(DeliveryMethod.INLINE, DeliveryMethod.UNKNOWN)
                    } == true
                } ?: return
                val payload = selection.second
                val campaign = selection.first.copy(payload = listOf(payload) + selection.first.payload.filter { it !== payload })
                val root = payload.contents.firstOrNull { it.step == null } ?: return
                if(root.deliveryMethod!=DeliveryMethod.TOOLTIP && token!=null && !token.current()) return
                if (!root.hasInAppElementsBeforePreparation(inAppPreparation != null) || root.deliveryMethod in listOf(DeliveryMethod.INLINE,DeliveryMethod.UNKNOWN)) return
                if (!withContext(Dispatchers.Main) { relevant() }) return
                if (!sessions.isCurrent(identity)) {
                    if(token!=null && !token.current()) return
                    continue
                }
                withContext(deliveryDispatcher) { visibleImpressionStore.load() }
                if (!withContext(Dispatchers.Main) { relevant() }) return
                if (!sessions.isCurrent(identity)) {
                    if(token!=null && !token.current()) return
                    continue
                }
                request = presentationGate.passiveRequest()
                val reservation = presentationGate.reserve(payload.campaignId, request)
                if (reservation == null) {
                    if (!sessions.isCurrent(identity)) {
                        if(token!=null && !token.current()) return
                        continue
                    }
                    return
                }
                var scheduled = false
                try {
                    if(root.deliveryMethod==DeliveryMethod.TOOLTIP) {
                        scheduled=withContext(Dispatchers.Main) {
                            if(isPresentationLocked || !relevant() || !sessions.isCurrent(identity)) false
                            else presentationGate.present(reservation,payload.contents.map { it.contentId }) {
                                val host=activity.get() ?: return@present false
                                deliverTooltip(host,root,campaign,selector,token,context,reservation) {
                                    GravitySDK.instance === this@GravitySDK && !headlessDisposed &&
                                        sessions.isCurrent(identity) && presentationGate.retains(reservation)
                                }.also { ownsTooltip=it }
                            }
                        }
                        return
                    }
                    val prepared = resolvedContent(root,campaign,inAppPreparation)
                    if (!sessions.isCurrent(identity)) {
                        if(token!=null && !token.current()) return
                        continue
                    }
                    if (prepared == null || !prepared.hasRenderableInAppElements() || prepared.deliveryMethod != root.deliveryMethod) return
                    scheduled = withContext(Dispatchers.Main) {
                        if (isPresentationLocked || !relevant() || !sessions.isCurrent(identity)) false
                        else presentationGate.present(reservation,payload.contents.map { it.contentId } + prepared.contentId) {
                            val host = activity.get() ?: return@present false
                            showBackendContentWithContext(host,prepared,campaign,pageContext=context,originalContentId=root.contentId)
                        }
                    }
                    if (!scheduled && !sessions.isCurrent(identity) && withContext(Dispatchers.Main) { relevant() }) continue
                    return
                } finally { if (!scheduled) presentationGate.cancel(reservation) }
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                AnchorRegistry.endRequest(anchorRequest)
                if(readyOwner) {
                    token?.pending = false
                    if(isPresentationLocked) token?.skippedByLock=true
                    token?.requested = sessions.isCurrent(attemptedIdentity) && token.version == registrationVersion
                    token?.let { AnchorRegistry.requestFinished(it,ownsTooltip) }
                    if (token != null && !token.requested && token.current() && presentationGate.sameScreen(screenRequest)) token.schedule()
                }
            }
        }
    }

    private var currentTooltip: TooltipOverlay? = null
    private var pendingTooltip: TooltipOverlay? = null
    private data class QueuedTooltip(val activity:WeakReference<Activity>,var content:CampaignContent,val campaign:Campaign,
        var token:AnchorRegistration?,val page:PageContext,val reservation:InAppPresentationGate.Reservation,val current:()->Boolean,
        val selector:String=token?.selector.orEmpty(),var waiting:WaitingTooltip?=null,
        val budget:ai.gravityfield.gravity_sdk.utils.TooltipPendingBudget=ai.gravityfield.gravity_sdk.utils.TooltipPendingBudget(),
        val requester:AnchorRegistration?=token,var needsPreparation:Boolean=false,var canceled:Boolean=false)
    private val tooltipQueue=java.util.ArrayDeque<QueuedTooltip>()
    private var preparingTooltip:QueuedTooltip?=null
    private val waitingTooltips=mutableSetOf<WaitingTooltip>()
    private inner class WaitingTooltip(val entry:QueuedTooltip) {
        private var active=true
        private val handler=android.os.Handler(android.os.Looper.getMainLooper())
        private val timeout=Runnable { drop(silent=true) }
        private val presentation=InAppPresentation({ complete -> complete(drop(silent=false)) },{})
        fun start() {
            waitingTooltips+=this
            presentationGate.queued(entry.reservation)
            inAppPresentations.register(presentation,entry.content.contentId,entry.campaign.payload.firstOrNull()?.campaignId,isShowing={false})
            AnchorRegistry.watchDelivery(this,entry.selector,::changed)
            entry.budget.resume(android.os.SystemClock.elapsedRealtime())
            handler.postDelayed(timeout,entry.budget.remaining(android.os.SystemClock.elapsedRealtime()))
            changed()
        }
        private fun detach() {
            entry.budget.pause(android.os.SystemClock.elapsedRealtime())
            active=false
            handler.removeCallbacks(timeout)
            AnchorRegistry.stopWatchingDelivery(this)
            waitingTooltips.remove(this)
            inAppPresentations.remove(presentation,entry.content.contentId)
        }
        fun drop(silent:Boolean?=null):Boolean {
            if(!active) return false
            detach();tooltipQueue.remove(entry)
            presentationGate.cancel(entry.reservation)
            if(silent!=null) AnchorRegistry.ended(entry.selector,silent,bound=entry.requester ?: entry.token)
            else entry.token?.let { AnchorRegistry.requestFinished(it,false) }
            drainTooltipQueue()
            return true
        }
        private fun changed() {
            if(!active) return
            val host=entry.activity.get()
            if(!entry.current() || host==null || host.isDestroyed || host.isFinishing) { drop();return }
            if(isPresentationLocked) {
                entry.token?.skippedByLock=true
                drop();return
            }
            if(entry.budget.remaining(android.os.SystemClock.elapsedRealtime())<=0) { drop(silent=true);return }
            val anchor=entry.requester?.let(AnchorRegistry::bindingFor) ?: AnchorRegistry.get(entry.selector)?.takeIf { it.eligible() } ?: return
            detach();entry.waiting=null;entry.token=anchor
            AnchorRegistry.bound(anchor)
            drainTooltipQueue()
        }
    }
    private fun waitForAnchor(entry:QueuedTooltip,front:Boolean=false) {
        val waiting=WaitingTooltip(entry);entry.waiting=waiting
        if(front) tooltipQueue.addFirst(entry) else tooltipQueue.addLast(entry)
        entry.requester?.let(AnchorRegistry::bound)
        waiting.start()
    }
    private fun tooltipContentIds()=listOfNotNull(currentTooltip?.contentId,pendingTooltip?.contentId,preparingTooltip?.content?.contentId).toSet()+waitingTooltips.map { it.entry.content.contentId }
    private fun deliverTooltip(activity:Activity,content:CampaignContent,campaign:Campaign,selector:String,
        requester:AnchorRegistration?,page:PageContext,reservation:InAppPresentationGate.Reservation,current:()->Boolean):Boolean {
        if(isPresentationLocked || inAppPresentations.containsScreenCoverExcept(tooltipContentIds())) return false
        val bound=requester?.let(AnchorRegistry::bindingFor) ?: AnchorRegistry.get(selector)?.takeIf { it.eligible() }
        val entry=QueuedTooltip(WeakReference(activity),content,campaign,requester,page,reservation,current,selector,needsPreparation=true)
        if(bound!=null) {
            entry.token=bound
            AnchorRegistry.bound(bound)
            presentationGate.queued(reservation)
            tooltipQueue.addLast(entry)
            drainTooltipQueue()
        } else {
            waitForAnchor(entry)
        }
        return true
    }
    private suspend fun prepareQueuedTooltip(entry:QueuedTooltip):Boolean {
        val original=entry.content
        val watchKey=Any()
        val job=kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val handler=android.os.Handler(android.os.Looper.getMainLooper())
        var accepted=false
        lateinit var presentation:InAppPresentation
        lateinit var timeout:Runnable
        fun cancelPreparation(silent:Boolean?=null) {
            if(entry.canceled) return
            entry.canceled=true
            handler.removeCallbacks(timeout)
            if(silent!=null) AnchorRegistry.ended(entry.selector,silent,bound=entry.requester ?: entry.token)
            inAppPresentations.remove(presentation,original.contentId)
            presentationGate.cancel(entry.reservation)
            if(preparingTooltip===entry) preparingTooltip=null
            job?.cancel()
            drainTooltipQueue()
        }
        timeout=object:Runnable {
            override fun run() {
                if(!entry.current()) { cancelPreparation();return }
                val remaining=entry.budget.remaining(android.os.SystemClock.elapsedRealtime())
                if(remaining<=0) cancelPreparation(silent=true) else handler.postDelayed(this,remaining)
            }
        }
        presentation=InAppPresentation({ complete ->
            val active=!entry.canceled
            cancelPreparation(silent=false)
            complete(active)
        },{})
        preparingTooltip=entry
        inAppPresentations.register(presentation,original.contentId,entry.campaign.payload.firstOrNull()?.campaignId,isShowing={false})
        AnchorRegistry.watchDelivery(watchKey,entry.selector) {
            if(!entry.current()) {
                cancelPreparation()
            } else {
                val now=android.os.SystemClock.elapsedRealtime()
                handler.removeCallbacks(timeout)
                if(AnchorRegistry.get(entry.selector)?.eligible()==true) entry.budget.pause(now) else {
                    entry.budget.resume(now)
                    handler.postDelayed(timeout,entry.budget.remaining(now))
                }
            }
        }
        try {
            val prepared=resolvedContent(original,entry.campaign,inAppPreparation)
            if(isPresentationLocked && entry.current()) entry.requester?.let {
                it.ready=true;it.skippedByLock=true;it.deferredExplicit=true;it.deferredPageContext=entry.page
            }
            if(entry.canceled || isPresentationLocked || !entry.current() || prepared==null ||
                prepared.deliveryMethod!=DeliveryMethod.TOOLTIP || !prepared.hasRenderableTooltipElements()) return false
            if(entry.budget.remaining(android.os.SystemClock.elapsedRealtime())<=0) {
                AnchorRegistry.ended(entry.selector,silent=true,bound=entry.requester ?: entry.token)
                return false
            }
            entry.content=prepared
            entry.needsPreparation=false
            presentationGate.bind(original.contentId,prepared.contentId)
            accepted=true
            return true
        } finally {
            handler.removeCallbacks(timeout)
            AnchorRegistry.stopWatchingDelivery(watchKey)
            inAppPresentations.remove(presentation,original.contentId)
            if(preparingTooltip===entry) preparingTooltip=null
            if(!accepted) {
                presentationGate.cancel(entry.reservation)
                if(entry.current()) entry.token?.let { AnchorRegistry.requestFinished(it,false) }
                drainTooltipQueue()
            }
        }
    }
    private fun drainTooltipQueue() {
        mainScope.launch {
            kotlinx.coroutines.yield()
            if(preparingTooltip!=null) return@launch
            if(inAppPresentations.containsScreenCoverExcept(tooltipContentIds())) return@launch
            while(tooltipQueue.isNotEmpty()) {
                val ready=tooltipQueue.firstOrNull { it.waiting==null } ?: return@launch
                val active=pendingTooltip ?: currentTooltip
                if(active!=null && active.selector!=ready.selector) return@launch
                tooltipQueue.remove(ready)
                val next=ready
                val activity=next.activity.get()
                if(activity==null || isPresentationLocked || !next.current()) {
                    presentationGate.cancel(next.reservation)
                    if(next.current()) next.token?.let { AnchorRegistry.requestFinished(it,false) }
                    continue
                }
                var bound=next.requester?.let(AnchorRegistry::bindingFor) ?: AnchorRegistry.get(next.selector)?.takeIf { it.eligible() }
                if(bound==null) { waitForAnchor(next,front=true);return@launch }
                next.token=bound
                if(next.needsPreparation) {
                    if(!prepareQueuedTooltip(next)) continue
                    bound=next.requester?.let(AnchorRegistry::bindingFor) ?: AnchorRegistry.get(next.selector)?.takeIf { it.eligible() }
                    if(bound==null) { waitForAnchor(next,front=true);return@launch }
                    next.token=bound
                }
                val host=bound.view?.context?.let { findOwner<Activity>(it) } ?: activity
                if(showTooltip(host,next.content,next.campaign,bound,next.page,next.reservation,next.current,fromQueue=true,budget=next.budget,requester=next.requester)) {
                    AnchorRegistry.bound(bound)
                    break
                }
                presentationGate.cancel(next.reservation)
                if(next.current()) AnchorRegistry.requestFinished(bound,false)
            }
        }
    }
    private fun showTooltip(activity: Activity, content: CampaignContent, campaign: Campaign,
        token: AnchorRegistration, pageContext: PageContext, reservation: InAppPresentationGate.Reservation,
        current: () -> Boolean,fromQueue:Boolean=false,
        budget:ai.gravityfield.gravity_sdk.utils.TooltipPendingBudget=ai.gravityfield.gravity_sdk.utils.TooltipPendingBudget(),
        requester:AnchorRegistration?=token): Boolean {
        if(isPresentationLocked) return false
        val active=pendingTooltip ?: currentTooltip
        val tooltipIds=tooltipContentIds()
        if (inAppPresentations.containsScreenCoverExcept(tooltipIds)) {
            Logger.i(TAG, "In-app already open, skipped content ${content.contentId}")
            return false
        }
        if(active!=null && active.selector!=token.selector || !fromQueue && active==null && tooltipQueue.isNotEmpty()) {
            presentationGate.queued(reservation)
            tooltipQueue.addLast(QueuedTooltip(WeakReference(activity),content,campaign,token,pageContext,reservation,current,budget=budget,requester=requester))
            return true
        }
        pendingTooltip?.dismiss(true)
        val originalIdentity = sessions.snapshot()
        val opening = modalImpression(content,campaign)
        opening.formPageContext = pageContext
        opening.formOriginalContentId = content.contentId
        var appeared = false
        var reselecting=false
        var presentation: InAppPresentation? = null
        lateinit var overlay: TooltipOverlay
        val appearance = ai.gravityfield.gravity_sdk.utils.TooltipAppearance(opening, {
            contentEventService.sendContentImpression(content,campaign)
        })
        overlay = TooltipOverlay(token,content,campaign,current,
            attached = {
                presentationGate.scoped {
                if (isPresentationLocked || !sessions.isCurrent(originalIdentity) || !current()) {
                    if(isPresentationLocked) token.skippedByLock=true
                    overlay.dismiss(true); return@scoped
                }
                currentTooltip?.takeUnless { it === overlay }?.dismiss(replacement=true)
                if(pendingTooltip===overlay) pendingTooltip=null
                currentTooltip = overlay
                registerOpening(opening)
                appeared = true
                presentationGate.attached(content.contentId)
                appearance.attach()
                }
            },
            visible = { _ -> presentationGate.scoped { if (current()) appearance.sample(frameDrawn = true) } },
            removed = { report ->
                if (currentTooltip === overlay) currentTooltip = null
                if (pendingTooltip === overlay) pendingTooltip = null
                inAppPresentations.remove(presentation,content.contentId)
                if (!reselecting && sessions.isCurrent(originalIdentity)) presentationGate.detached(content.contentId,reservation)
                if(!reselecting && GravitySDK.instance===this@GravitySDK && !headlessDisposed && sessions.isCurrent(originalIdentity) &&
                    currentTooltip?.selector!=token.selector && pendingTooltip?.selector!=token.selector &&
                    preparingTooltip?.selector!=token.selector && tooltipQueue.none { it.selector==token.selector && it.current() }) {
                    AnchorRegistry.requestFinished(token,false)
                }
                presentationGate.scoped {
                    if (report && appeared && GravitySDK.instance === this@GravitySDK && !headlessDisposed && sessions.isCurrent(originalIdentity)) contentEventService.sendContentClosed(content,campaign)
                }
                drainTooltipQueue()
            },
            action = { model -> presentationGate.scoped {
                if (current()) onClickHandler(model,content,campaign,activity,{ overlay.dismiss() },opening,
                    replaceCallback = { overlay.dismiss(true) }, sourceIsCurrent = { !overlay.isClosing && current() })
            } },
            fontResId = uiSettings?.fontResId,
            hostIsCovered = { !AnchorRegistry.isScreenCurrent(token) || token.hostDialogCoversAnchor() ||
                inAppPresentations.containsScreenCoverExcept(tooltipContentIds()) },
            beforeAttachmentLost = {
                if(appeared || reselecting || !current()) false else {
                    reselecting=true
                    overlay.dismiss(true)
                    waitForAnchor(QueuedTooltip(WeakReference(activity),content,campaign,token,pageContext,reservation,current,budget=budget,requester=requester),front=true)
                    true
                }
            },

        )
        presentation = InAppPresentation({ complete -> complete(overlay.dismiss()) },{})
        return overlay.mount().also { mounted ->
            if (mounted) {
                pendingTooltip=overlay
                inAppPresentations.register(presentation, content.contentId,
                    campaign.payload.firstOrNull()?.campaignId, isShowing = { overlay.isDisplaying })
            }
            else inAppPresentations.remove(presentation,content.contentId)
        }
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
    ): ContentResponse? = getContentBySelector(selector, pageContext, rules, inlinePlacement = false)

    internal suspend fun getInlineContentBySelector(
        selector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
        placeholderId: String? = null,
    ): ContentResponse? = getContentBySelector(selector, pageContext, rules, inlinePlacement = true, placeholderId = placeholderId)

    private suspend fun getContentBySelector(
        selector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
        inlinePlacement: Boolean,
        placeholderId: String? = null,
    ): ContentResponse? {
        requireInitialized()
        if (GravitySDK.instance !== this || inlinePlacement && !inlineIsActive) return null
        val identity = sessions.snapshot()
        val config = SdkConfiguration.snapshot
        val response = repository.chooseBySelector(selector, config.options, config.contentSettings, identity, pageContext, rules) ?: return null
        return presentationGate.scoped {
            if (inlinePlacement && !inlineIsActive || !sessions.isCurrent(identity)) return@scoped null
            val accepted = if (inlinePlacement) response.preparingInlineVisibility() else response
            if (inlinePlacement) accepted.registerInlineVisibleImpressions(placeholderId = placeholderId)
            sendContentLoaded(accepted)
            accepted
        }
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
        if (GravitySDK.instance !== this) return null
        val identity = sessions.snapshot()
        val config = SdkConfiguration.snapshot
        val response = repository.chooseBySelectorWithDetails(
            selector = selector,
            options = config.options,
            contentSettings = config.contentSettings,
            identity = identity,
            pageContext = pageContext,
            rules = rules,
        ) ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(identity)) return@scoped null
            sendContentLoaded(response.data)
            callbackContent(response)
            response
        }
    }

    fun dispose() {
        requireInitialized()
        presentationGate.scoped {
            headlessDisposed = true
            headlessGeneration++
        }
        invalidateForms()
        if (GravitySDK.instance === this) AnchorRegistry.dispose()
        presentationGate.reset()
        if (_instance === this) repository.invalidateChooseInstance()
        stopEventQueueRuntime()
        // A disposed instance that is still the current one ends its queue's loop.
        if (_instance === this) stopEventQueueLoop()
        ioScope.cancel()
        mainScope.cancel()
        presentationLockListener = null
    }

    private suspend fun handleCampaignIdsResponse(
        response: CampaignIdsResponse,
        pageContext: PageContext,
        activityContext: Context,
        request: InAppPresentationGate.Request,
        currentUser: SessionManager.Request,
        revision: Long,
        startedAtMillis: Long,
    ) {
        fun isEligible(): Boolean = presentationGate.scoped {
            GravitySDK.instance === this@GravitySDK &&
                presentationGate.isCurrent(request) && sessions.isCurrent(currentUser) &&
                presentationRevision.canPresent(revision, active = true, locked = isPresentationLocked)
        }
        var freshnessStartedAt = startedAtMillis
        if (!isEligible() || !isAutomaticContentFresh(startedAtMillis, automaticPresentationClockMillis(), staleContentTimeoutMillis, 0)) return
        // Await restore off main rather than skip the first campaign response during startup.
        withContext(deliveryDispatcher) { visibleImpressionStore.load() }
        val activity = findOwner<Activity>(activityContext) ?: return
        val sortedByPriority = response.campaigns.sortedByDescending { it.priority ?: 0 }
        for (campaignId in sortedByPriority) {
            val delayMillis = (campaignId.delayTime?.toLong() ?: 0L).coerceAtLeast(0L)
            if (!isEligible()) return
            val reservation = presentationGate.reserve(campaignId.campaignId, request) ?: continue
            var shown = false
            try {
                val result = getContentByCampaignId(campaignId.campaignId, pageContext, currentUser, presentation = true) ?: continue
                val campaign = result.data.firstOrNull() ?: continue
                val payload = campaign.payload.firstOrNull() ?: continue
                val content = payload.contents.firstOrNull { it.step == null } ?: continue
                val emptyOnPurpose = payload.campaignId == campaignId.campaignId && payload.isEmptyOnPurpose()
                if (!emptyOnPurpose && !content.hasInAppElementsBeforePreparation(inAppPreparation != null)) continue
                val budgetPausedAt = automaticPresentationClockMillis()
                if (!awaitAutomaticPresentationDelay(delayMillis) { isEligible() }) return
                // PREPARATION-014 checks age before preparation; ownership remains live afterwards.
                if (!isAutomaticContentFresh(freshnessStartedAt, automaticPresentationClockMillis(), staleContentTimeoutMillis, delayMillis)) return
                shown = if (emptyOnPurpose) countEmptyVariation(activity, content, campaign, reservation) { isEligible() }
                else prepareAndShowBackendContent(
                    activity, content, campaign, revision,
                    reservation = reservation, contentIds = payload.contents.map { it.contentId }, pageContext = pageContext,
                    isEligible = { isEligible() },
                )
                // An inactive screen keeps the empty variation for the next entry instead of opening another campaign.
                if (emptyOnPurpose && !shown && !withContext(Dispatchers.Main.immediate) { isActivityActive(activity, requireResumed = true) }) return
                // A rejected candidate's wait must not age the following candidate's fetch.
                val presentationWait = (automaticPresentationClockMillis() - budgetPausedAt).coerceAtLeast(0L)
                freshnessStartedAt = if (freshnessStartedAt > Long.MAX_VALUE - presentationWait) Long.MAX_VALUE
                    else freshnessStartedAt + presentationWait
                if (shown) return
            } finally {
                if (!shown) presentationGate.cancel(reservation)
            }
        }
    }

    /** Counts an empty variation at the step that opens a window; true ends this entry, as a shown window does. */
    private suspend fun countEmptyVariation(
        activity: Activity,
        content: CampaignContent,
        campaign: Campaign,
        reservation: InAppPresentationGate.Reservation,
        isEligible: () -> Boolean,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        // A window would wait for its screen to resume; here only a resumed screen counts.
        if (!isEligible() || !isActivityActive(activity, requireResumed = true) ||
            activity.window?.decorView?.isShown != true) return@withContext false
        presentationGate.present(reservation, listOf(content.contentId)) {
            !isBlockedByOpenInApp(content, campaign) &&
                enqueueModalVisibleImpression(content, GravityRepository.instance.userForRequest(user), reservation.campaignId)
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
        pageContext: PageContext? = null,
        sourceForm: FormBinding? = null,
        sourceOpeningSequence: Long? = null,
        sourceIsCurrent: (() -> Boolean)? = null,
        ignoresPresentationLock: Boolean = false,
        afterShown: (() -> Unit)? = null,
        isEligible: () -> Boolean = { true },
    ): Boolean {
        val openingSequence = sourceOpeningSequence ?: inAppOpeningSequence
        fun canPresent() = isEligible() && GravitySDK.instance === this@GravitySDK &&
            (if (ignoresPresentationLock) isActivityActive(activity)
                else presentationRevision.canPresent(revision, isActivityActive(activity), isPresentationLocked)) &&
            (sourceOpeningSequence == null || openingSequence == inAppOpeningSequence) &&
            (sourceForm == null || sourceForm.owns && openingSequence == inAppOpeningSequence && !sourceForm.session.finished && sessions.isCurrent(sourceForm.identity)) && sourceIsCurrent?.invoke() != false
        if (!withContext(Dispatchers.Main.immediate) { canPresent() }) return false

        val prepared = resolvedContent(content, campaign, inAppPreparation) ?: run {
            Logger.i(TAG, "In-app preparation skipped content ${content.contentId}")
            return false
        }

        if (!prepared.hasRenderableInAppElements()) return false
        if (sourceIsCurrent != null && prepared.deliveryMethod != content.deliveryMethod) return false
        return withContext(Dispatchers.Main.immediate) {
            if (!canPresent()) return@withContext false
            presentationGate.bind(content.contentId, prepared.contentId)
            val shown=if (reservation != null) {
                if (activity.window?.decorView?.isShown != true) return@withContext false
                presentationGate.present(reservation, contentIds) {
                    showBackendContentWithContext(activity, prepared, campaign, item, opening, pageContext, content.contentId)
                }
            } else {
                showBackendContentWithContext(activity, prepared, campaign, item, opening, pageContext, content.contentId)
            }
            if(shown) afterShown?.invoke()
            shown
        }
    }

    private fun isActivityActive(activity: Activity, requireResumed: Boolean = inAppPreparation != null): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!requireResumed) return true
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

            is ContentClickEngagement -> contentEventService.sendContentClick(engagement.content)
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
            drainTooltipQueue()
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
        presentation: Boolean = false,
    ): ContentResponse? {
        requireInitialized()
        if (GravitySDK.instance !== this) return null
        val config = SdkConfiguration.snapshot
        val response = repository.chooseByCampaignId(campaignId, config.options, config.contentSettings, currentUser, pageContext, rules, presentation)?.selectRequestedVariation(campaignId) ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(currentUser)) return@scoped null
            val hasAutomaticRoot = response.data.firstOrNull()?.payload?.firstOrNull()?.contents?.any { it.step == null } == true
            if (!presentation || hasAutomaticRoot) sendContentLoaded(response)
            response
        }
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
        requestConfig: SdkConfigurationSnapshot = SdkConfiguration.snapshot,
        notifyContentLoaded: Boolean = true,
        rules: List<RtRule>? = null,
    ): GravityDataResponse<ContentResponse>? {
        requireInitialized()
        if (GravitySDK.instance !== this) return null
        val response = repository.chooseByCampaignIdWithDetails(
            campaignId = campaignId,
            options = requestConfig.options,
            contentSettings = requestConfig.contentSettings,
            identity = currentUser,
            pageContext = pageContext,
            rules = rules,
        )?.let { it.copy(data = it.data.selectRequestedVariation(campaignId)) } ?: return null
        return presentationGate.scoped {
            if (!sessions.isCurrent(currentUser)) return@scoped null
            if (notifyContentLoaded) {
                sendContentLoaded(response.data)
                callbackContent(response)
            }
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
    ): ContentResponse? = getContentByGroupSelector(groupSelector, pageContext, rules, inlinePlacement = false)

    internal suspend fun getInlineContentByGroupSelector(
        groupSelector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
    ): ContentResponse? = getContentByGroupSelector(groupSelector, pageContext, rules, inlinePlacement = true)

    private suspend fun getContentByGroupSelector(
        groupSelector: String,
        pageContext: PageContext,
        rules: List<RtRule>?,
        inlinePlacement: Boolean,
    ): ContentResponse? {
        requireInitialized()
        if (GravitySDK.instance !== this || inlinePlacement && !inlineIsActive) return null
        val identity = sessions.snapshot()
        val config = SdkConfiguration.snapshot
        val response = repository.chooseByGroup(
            group = groupSelector,
            options = config.options,
            contentSettings = config.contentSettings,
            identity = identity,
            pageContext = pageContext,
            rules = rules,
        ) ?: return null
        return presentationGate.scoped {
            if (inlinePlacement && !inlineIsActive || !sessions.isCurrent(identity)) return@scoped null
            val accepted = if (inlinePlacement) response.preparingInlineVisibility() else response
            if (inlinePlacement) accepted.registerInlineVisibleImpressions(list = true)
            sendContentLoaded(accepted)
            accepted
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
        if (!sessions.isCurrent(identity)) return@scoped cache
        val previous = inlineViewCache.get(selector, pageContext)
        // Coalesced callers receiving the same response must adopt the same load ledger.
        val accepted = if (cache.content != null && previous?.content === cache.content)
            cache.copy(singleVisibility = previous.singleVisibility) else cache
        inlineViewCache.put(selector, pageContext, accepted, identity.inlineIdentityVersion)
        accepted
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
        if (sessions.isCurrent(identity)) inlineListViewCache.put(groupSelector, pageContext, cache, identity.inlineIdentityVersion)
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
                    repository.trackEngagementEvent(event.urls, apiKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.e("EngagementEvent", "Engagement delivery failed: ${error.javaClass.simpleName}", cause = error)
                }
            }
        }
    }

    private var inAppOpeningSequence = 0L
    private fun registerOpening(opening: ModalImpressionSession) {
        if(!opening.registeredInAppHost) {opening.registeredInAppHost = true;inAppOpeningSequence++}
    }
    private val formBindings = java.util.concurrent.CopyOnWriteArrayList<FormBinding>()

    private fun formBinding(content: CampaignContent, campaign: Campaign, opening: ModalImpressionSession): FormBinding? {
        registerOpening(opening)
        val hasForms = FormSession.containsForms(content) || campaign.payload.any { v -> v.contents.any(FormSession::containsForms) }
        if(opening.formSession == null && hasForms) {
            val p = opening.formPageContext
            opening.formSession = FormSession(p.copy(data=p.data.toList(),utm=p.utm?.toMap(),attributes=p.attributes.toMap()))
            opening.formIdentity = sessions.snapshot()
        }
        val session = opening.formSession ?: return null
        val originalId = opening.formOriginalContentId ?: content.contentId
        val variation = campaign.payload.firstOrNull { v -> v.contents.any { it.contentId == originalId } }
        return FormBinding(session,content,campaign,opening,opening.formIdentity!!,variation).also {
            session.showStep(content)
            session.owner = it.token
            formBindings += it
        }
    }

    private fun invalidateForms() {
        formBindings.toList().forEach { form ->
            form.silent = true
            form.opening.invalidate()
            form.session.finish("invalidated")
            if(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) form.dismiss()
            else android.os.Handler(android.os.Looper.getMainLooper()).post { form.dismiss() }
        }
    }

    private fun submitForm(form: FormBinding, model: OnClickModel, context: Context) {
        val action = model.submitForm ?: return
        val activity = findOwner<Activity>(context) ?: return
        if (form.session.isSubmitting) return
        val revision = presentationRevision.current
        val transition = ++form.opening.transitionSequence
        form.opening.transitionJob?.cancel()
        form.opening.transitionJob = mainScope.launch(Dispatchers.Main.immediate) {
            if(!form.owns || !sessions.isCurrent(form.identity) || GravitySDK.instance !== this@GravitySDK) return@launch
            val openingSequence = inAppOpeningSequence
            form.session.submit(action,form.content.variables?.elements.orEmpty(),form.variation?.campaignId,form.variation?.experienceId,
                track = { trackEngagementEvent(Action.SUBMIT_FORM,form.content.events) },
                emit = { event ->
                    val delivery = repository.prepareEventDelivery()
                    val raisedAt = Date()
                    val acceptedOptions = SdkConfiguration.snapshot.options
                    val acceptedIdentity = sessions.snapshot()
                    persistenceScope.launch(EventDeliveryContext(delivery)) {
                        try { repository.event(listOf(event),raisedAt,form.session.pageContext,acceptedOptions,acceptedIdentity) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Logger.e(TAG,"Form event delivery failed", cause = e) }
                    }
                },
                close = { form.awaitDismiss() },
                navigate = { effect ->
                    if(effect.effect == "open_url") callbackTrackingEvent(FollowUrlEvent(effect.url!!,effect.urlType,form.content,form.campaign))
                    else callbackTrackingEvent(FollowDeeplinkEvent(effect.deeplink!!,form.content,form.campaign))
                },
                step = { number ->
                    val targets = form.campaign.payload.flatMap { it.contents }.filter { it.step == number }
                    if(targets.size > 1) Logger.i(TAG,"Duplicate form step; first match selected")
                    val target = targets.firstOrNull()
                    if(target != null && target.deliveryMethod in listOf(DeliveryMethod.MODAL,DeliveryMethod.BOTTOM_SHEET,DeliveryMethod.FULL_SCREEN,DeliveryMethod.SNACK_BAR)) {
                        prepareAndShowBackendContent(activity, target, form.campaign, revision,
                            opening = form.opening, sourceForm = form, sourceOpeningSequence = openingSequence,
                            sourceIsCurrent = { form.owns && form.opening.transitionSequence == transition },
                            // The step finishes a form already on screen; a lock stops only new in-apps.
                            ignoresPresentationLock = true,
                            afterShown = {
                                form.silent = true
                                form.transferring = true
                                form.dismiss()
                            })
                    }
                },
                report = { Logger.e(TAG,"Form callback failed") },
            )
        }
    }

    private fun showBackendContent(
        activity: Activity, content: CampaignContent, campaign: Campaign,
        item: Item? = null, opening: ModalImpressionSession? = null,
    ): Boolean = showBackendContentWithContext(activity,content,campaign,item,opening)

    private fun showBackendContentWithContext(
        activity: Activity,
        content: CampaignContent,
        campaign: Campaign,
        item: Item? = null,
        opening: ModalImpressionSession? = null,
        pageContext: PageContext? = null,
        originalContentId: String = content.contentId,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed || activity.window?.decorView !is ViewGroup || !content.hasRenderableInAppElements()) return false
        if (isBlockedByOpenInApp(content, campaign, opening)) return false
        val impression = opening ?: modalImpression(content, campaign)
        val host = InAppHost(activity)
        impression.formOriginalContentId = originalContentId
        if (pageContext != null) impression.formPageContext = pageContext
        when (content.deliveryMethod) {
            DeliveryMethod.MODAL -> showModal(host, content, campaign, item, impression)
            DeliveryMethod.BOTTOM_SHEET -> showBottomSheet(host, content, campaign, item, impression)
            DeliveryMethod.FULL_SCREEN -> showFullScreen(host, content, campaign, item, impression)
            DeliveryMethod.SNACK_BAR -> {
                if (content.templateSystemName == null || content.templateSystemName == TemplateSystemName.UNKNOWN || content.variables?.frameUI == null) return false
                showSnackbar(host, content, campaign, impression)
            }
            DeliveryMethod.TOOLTIP, DeliveryMethod.INLINE, DeliveryMethod.UNKNOWN -> return false
        }
        return true
    }

    private fun isBlockedByOpenInApp(content: CampaignContent, campaign: Campaign, opening: ModalImpressionSession? = null): Boolean {
        // A live window outlasts the gate timeout or WRIMP acknowledgement. Shared
        // openings may advance to another step, but never mount the same content twice.
        if (inAppPresentations.contains(content.contentId) ||
            (opening == null && campaign.payload.firstOrNull()?.campaignId?.let {
                inAppPresentations.containsCampaign(it)
            } == true)) return true
        // One in-app at a time: a new snackbar is skipped while any SDK in-app is open,
        // a new modal, fullscreen or bottom sheet while another one of those is open.
        // A visible snackbar does not block them, and next steps are still shown.
        if (opening == null && (if (content.deliveryMethod == DeliveryMethod.SNACK_BAR) {
                inAppPresentations.containsAny()
            } else {
                inAppPresentations.containsScreenCover()
            })) {
            Logger.i(TAG, "In-app already open, skipped content ${content.contentId}")
            return true
        }
        return false
    }

    private fun showModal(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        item: Item?,
        opening: ModalImpressionSession,
    ) {
        val form = formBinding(content,campaign,opening)
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned && (form?.reportClose() ?: true) }) { complete ->
            form?.requestDismiss()
            if(form?.silent != true || form.transferring) opening.explicitClose()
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
        form?.dismiss = ::dismiss
        form?.awaitDismiss = {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                presentation.close { if(continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
            }
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            form = form,
            trackedContentId = content.contentId,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(decorFitsSystemWindows = form == null)) {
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
                            acceptsClick = { presentation.acceptsActions },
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

        val form = formBinding(content,campaign,opening)
        val dismissController = DismissController()
        var requestClose: (((Boolean) -> Unit) -> Unit)? = null
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned && (form?.reportClose() ?: true) }) { complete ->
            form?.requestDismiss()
            if(form?.silent != true || form.transferring) opening.explicitClose()
            if (dismissController.listener == null) complete(false)
            else if (opening.isAbandoned || form?.silent == true) { dismissController.dismiss(); complete(true) }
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
        form?.dismiss = ::dismiss
        form?.awaitDismiss = {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                presentation.close { if(continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
            }
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            form = form,
            trackedContentId = content.contentId,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            val state = rememberPresentationSheetState()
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
                modifier = Modifier.conditional(content.hasProductsGrid() || !content.hasWebView()) {
                    windowInsetsPadding(topInsets)
                },
                onDismissRequest = ::dismiss,
                shape = RoundedCornerShape(
                    topStart = cornerRadius.dp, topEnd = cornerRadius.dp
                ),
                containerColor = container?.style?.backgroundColor
                    ?: BottomSheetDefaults.ContainerColor,
                dragHandle = gravityDragHandleSlot(frameUI?.dragHandle),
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
                            acceptsClick = { presentation.acceptsActions },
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
        val form = formBinding(content,campaign,opening)
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { opening.hasAppeared && !opening.isAbandoned && (form?.reportClose() ?: true) }) { complete ->
            form?.requestDismiss()
            if(form?.silent != true || form.transferring) opening.explicitClose()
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
        form?.dismiss = ::dismiss
        form?.awaitDismiss = {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                presentation.close { if(continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
            }
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            onExternalRemoval = ::dismiss,
            opening = opening,
            form = form,
            trackedContentId = content.contentId,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background { presentation.close() } },
        ) {
            val body: @Composable () -> Unit = {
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
                        acceptsClick = { presentation.acceptsActions },
                    )
                },
                item,
            )
            }
            if(form == null) body() else Dialog(onDismissRequest=::dismiss,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) { FormWindow { body() } }
        }
    }

    private fun showSnackbar(
        host: InAppHost,
        content: CampaignContent,
        campaign: Campaign,
        opening: ModalImpressionSession,
    ) {
        registerOpening(opening)
        val template = content.templateSystemName
        if (template == null || template == TemplateSystemName.UNKNOWN) return
        opening.formSession?.showStep(content)

        // Apply accessibility's recommendation once for the whole showing, including remounts.
        var recommendedDurationMillis: Long? = null
        // Activity recreation remounts this showing; retain the first timer's start.
        var durationStartedAt: Long? = null
        val originalIdentity = sessions.snapshot()
        var appeared = false
        var dismissRequested = false
        var overlayState: GravitySnackbarOverlayState? = null
        fun isCurrent() = GravitySDK.instance === this && sessions.isCurrent(originalIdentity) && !opening.isAbandoned &&
            overlayState?.isDismissed != true
        val dismissController = DismissController()
        val presentation = registerInApp(host, content, campaign, reportClose = { appeared }) { complete ->
            opening.explicitClose()
            val attached = dismissController.listener != null
            dismissController.dismiss()
            if (attached && !appeared) presentationGate.closed(content.contentId)
            complete(attached)
        }
        fun dismiss() {
            dismissRequested = true
            val state = overlayState
            val activity = host.activity
            if (state == null || activity == null || activity.isFinishing || activity.isDestroyed) {
                presentation.close()
            } else {
                state.dismiss()
            }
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
                acceptsClick = { !dismissRequested && presentation.acceptsActions && isCurrent() },
            )
        }

        showOverlay(
            host = host,
            dismissController = dismissController,
            onBack = ::dismiss,
            handleBack = false,
            onExternalRemoval = { presentation.close() },
            opening = opening,
            trackedContentId = content.contentId,
            onAbandoned = { presentationGate.closed(content.contentId) },
            onBackground = { opening.background {}; presentation.close() },
        ) {
            // Capture once per mount: finish the current exit, but never restart it after recreation.
            val dismissOnMount = remember { dismissRequested }
            if (dismissOnMount) {
                LaunchedEffect(Unit) { presentation.close() }
                return@showOverlay
            }
            val state = remember { GravitySnackbarOverlayState() }
            overlayState = state
            BackHandler(enabled = !state.isDismissed) { dismiss() }
            val accessibilityManager = LocalAccessibilityManager.current
            LaunchedEffect(content) {
                val durationMillis = recommendedDurationMillis ?: content.snackbarDurationMillis(accessibilityManager)
                    .also { recommendedDurationMillis = it }
                val now = SystemClock.elapsedRealtime()
                val startedAt = durationStartedAt ?: now.also { durationStartedAt = it }
                val remaining = if (durationMillis == Long.MAX_VALUE) Long.MAX_VALUE else {
                    (durationMillis - (now - startedAt).coerceAtLeast(0L)).coerceAtLeast(0L)
                }
                showGravitySnackbar(state, remaining)
                presentation.close()
            }
            val activity = host.activity ?: return@showOverlay
            val decorView = activity.window.decorView as ViewGroup
            val statusBarTopPx = WindowInsets.statusBars.getTop(LocalDensity.current)
            val view = LocalView.current
            GravitySnackbarOverlay(
                state = state,
                topOffsetPx = {
                    val location = IntArray(2)
                    view.getLocationInWindow(location)
                    snackbarTopOffsetPx(activity, decorView, statusBarTopPx) - location[1]
                },
                onSwipeDismiss = ::dismiss,
            ) {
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

    internal fun onClickHandler(
        onClickModel: OnClickModel,
        content: CampaignContent,
        campaign: Campaign,
        context: Context,
        dismissCallback: (() -> Unit)? = null,
        opening: ModalImpressionSession? = null,
        replaceCallback: (() -> Unit)? = null,
        sourceIsCurrent: (() -> Boolean)? = null,
        acceptsClick: (() -> Boolean)? = sourceIsCurrent,
    ) {
        if (acceptsClick?.invoke() == false) return
        val action = onClickModel.action
        val form = formBindings.lastOrNull { it.content === content && it.opening === opening && !it.removed }
        if (form != null && (form.silent || !sessions.isCurrent(form.identity) ||
            (form.owns && form.session.finished) ||
            (!form.owns && action != Action.CLOSE && action != Action.CANCEL))) return
        if (action == Action.SUBMIT_FORM) {
            if (form != null) submitForm(form,onClickModel,context)
            else if (content.deliveryMethod == DeliveryMethod.SNACK_BAR && onClickModel.closeOnClick) dismissCallback?.invoke()
            return
        }
        if (action == Action.UNKNOWN) {
            if (onClickModel.closeOnClick && (form == null ||
                content.deliveryMethod in listOf(DeliveryMethod.MODAL,DeliveryMethod.BOTTOM_SHEET,DeliveryMethod.FULL_SCREEN) &&
                !form.session.protectsUnknownAction)) {
                form?.session?.finish("dismiss")
                dismissCallback?.invoke()
            }
            return
        }

        if(form?.owns == true && (action == Action.CLOSE || action == Action.CANCEL)) form.session.finish("explicitClose")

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
                    resolveStep(campaign, nextStep)
                        ?: run { closeOldStep(); return }

                val activity = findOwner<Activity>(context) ?: run { closeOldStep(); return }

                val revision = presentationRevision.current
                val openingSequence = inAppOpeningSequence
                val transition = opening?.let { ++it.transitionSequence }
                opening?.transitionJob?.cancel()
                val preparationJob = ioScope.launch {
                    var shown = false
                    try {
                        shown = prepareAndShowBackendContent(activity, targetContent, campaign, revision, item, opening = opening, sourceForm = form, sourceOpeningSequence = openingSequence, sourceIsCurrent = sourceIsCurrent,
                            afterShown = if(content.deliveryMethod==DeliveryMethod.TOOLTIP) replaceCallback else null,
                            isEligible = {
                                (opening == null || opening.transitionSequence == transition) &&
                                    (acceptsClick?.invoke() != false || !inAppPresentations.contains(content.contentId))
                            })
                    } finally {
                        if(form != null && opening?.transitionSequence == transition) form.transferring = shown
                        if (opening != null) {
                            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                                // As on Flutter, the next step replaces the current one whatever
                                // closeOnClick says; the shared opening keeps it one showing.
                                if (shown) (replaceCallback ?: dismissCallback)?.invoke()
                                else if (opening.transitionSequence == transition && openingSequence == inAppOpeningSequence &&
                                    acceptsClick?.invoke() != false && sourceIsCurrent?.invoke() != false &&
                                    (form == null || form.owns && !form.session.finished && sessions.isCurrent(form.identity))) closeOldStep()
                            }
                        }
                    }
                }
                opening?.transitionJob = preparationJob
            }

            else -> {}
        }
    }

    private fun callbackContent(response: GravityDataResponse<ContentResponse>) {
        val callback = gravityContentCallback ?: return
        mainScope.launch {
            try { callback(response) }
            catch (e: Exception) { Logger.e(TAG, "Host content callback failed", cause = e) }
        }
    }

    internal fun callbackTrackingEvent(event: TrackingEvent) {
        mainScope.launch {
            try { gravityEventCallback.invoke(event) }
            catch (e: Exception) { Logger.e(TAG, "Host event callback failed", cause = e) }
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
        handleBack: Boolean = true,
        onExternalRemoval: () -> Unit = {},
        opening: ModalImpressionSession? = null,
        form: FormBinding? = null,
        trackedContentId: String? = null,
        onAbandoned: () -> Unit = {},
        onBackground: () -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        val fontResId = uiSettings?.fontResId
        val ownerIdentity = sessions.snapshot()
        var gateAttached = false
        // Per showing, not per Activity: a configuration recreation remounts the same presentation.
        val analytics = PresentationAnalytics()
        val presentationState = InAppPresentationState()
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
            presentationState.release()
            host.recreating = false
            form?.let { it.removed = true; formBindings.remove(it) }
            if (gateAttached && sessions.isCurrent(ownerIdentity)) trackedContentId?.let { presentationGate.detached(it) }
            gateAttached = false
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
            if (mountId > 1) {
                presentationState.capture()
                analytics.remounted()
            }
            val view = ComposeView(activity).apply {
                tag = GRAVITY_OVERLAY_TAG
                setContent {
                    val font = remember(fontResId) {
                        if (fontResId != null) FontFamily(Font(fontResId)) else FontFamily.Default
                    }
                    BackHandler(enabled = handleBack) { onBack.invoke() }
                    CompositionLocalProvider(
                        LocalAppFont provides font,
                        LocalModalImpression provides opening,
                        LocalFormSession provides form?.session,
                        LocalFormOwner provides form?.token,
                        LocalOverlayRemovalState provides removalState,
                        LocalPresentationAnalytics provides analytics,
                        LocalInAppPresentationState provides presentationState,
                    ) {
                        content()
                    }
                }
                z = (decorView.children.maxOfOrNull { it.z } ?: 0f) + 1
                // Bind the SDK subtree to its current host even when Android preserves the decor.
                (activity as? LifecycleOwner)?.let { setViewTreeLifecycleOwner(it) }
                (activity as? SavedStateRegistryOwner)?.let { setViewTreeSavedStateRegistryOwner(it) }
                (activity as? ViewModelStoreOwner)?.let { setViewTreeViewModelStoreOwner(it) }
                (activity as? OnBackPressedDispatcherOwner)?.let { setViewTreeOnBackPressedDispatcherOwner(it) }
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
                    override fun onViewAttachedToWindow(v: View) {
                        removalState.generation++
                        if (!gateAttached && trackedContentId != null && sessions.isCurrent(ownerIdentity)) {
                            presentationGate.attached(trackedContentId)
                            gateAttached = true
                        }
                    }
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
            dismissController.listener = {
                if (form != null) {
                    (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .hideSoftInputFromWindow(view.windowToken, 0)
                }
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

/** The font from UISettings, for inline placements composed inside the host's own tree. */
@Composable
internal fun rememberAppFont(): FontFamily {
    val fontResId = GravitySDK.instance.uiSettings?.fontResId
    return remember(fontResId) { fontResId?.let { FontFamily(Font(it)) } ?: FontFamily.Default }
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
