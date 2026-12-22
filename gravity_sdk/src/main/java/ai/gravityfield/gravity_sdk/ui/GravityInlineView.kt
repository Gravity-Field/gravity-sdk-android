package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.rememberAppFont
import ai.gravityfield.gravity_sdk.LocalScrollProvider
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.models.internal.ScrollProvider
import ai.gravityfield.gravity_sdk.network.ContentResponse
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import ai.gravityfield.gravity_sdk.models.ElementType
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("UseKtx")
class GravityInlineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AbstractComposeView(context, attrs, defStyleAttr) {

    private val selector: String
    private val colorInt: Int
    private val cornerRadius: Float
    private val cornerRadiusTopStart: Float
    private val cornerRadiusTopEnd: Float
    private val cornerRadiusBottomStart: Float
    private val cornerRadiusBottomEnd: Float
    private val loaderLayoutResId: Int

    private var inlinePlaceholderId by mutableStateOf<String?>(null)
    private var requestedHeight by mutableStateOf<Float?>(null)
    private var onLoaded: (() -> Unit)? = null

    init {
        // A temporary detach must keep the request and loaded content. The host lifecycle
        // still disposes the composition; detached stale requests wait for reattachment.
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val typedArray = context.obtainStyledAttributes(
            attrs,
            R.styleable.GravityInlineView,
            defStyleAttr,
            0
        )
        selector = typedArray.getString(R.styleable.GravityInlineView_selector)
            ?: throw Exception("GravitySDK: selector must be provided to GravityInlineView")
        inlinePlaceholderId = typedArray.getString(R.styleable.GravityInlineView_gravityPlaceholderId)
        if (typedArray.hasValue(R.styleable.GravityInlineView_gravityContentHeight)) {
            requestedHeight = typedArray.getDimension(R.styleable.GravityInlineView_gravityContentHeight, 0f) /
                context.resources.displayMetrics.density
        }
        colorInt = typedArray.getColor(
            R.styleable.GravityInlineView_color,
            ContextCompat.getColor(context, android.R.color.transparent)
        )
        cornerRadius =
            typedArray.getDimension(R.styleable.GravityInlineView_cornerRadius, -1f)
        cornerRadiusTopStart =
            typedArray.getDimension(R.styleable.GravityInlineView_cornerRadiusTopStart, 0f)
        cornerRadiusTopEnd =
            typedArray.getDimension(R.styleable.GravityInlineView_cornerRadiusTopEnd, 0f)
        cornerRadiusBottomStart =
            typedArray.getDimension(R.styleable.GravityInlineView_cornerRadiusBottomStart, 0f)
        cornerRadiusBottomEnd =
            typedArray.getDimension(R.styleable.GravityInlineView_cornerRadiusBottomEnd, 0f)
        loaderLayoutResId =
            typedArray.getResourceId(R.styleable.GravityInlineView_loaderLayout, -1)
        typedArray.recycle()
    }

    private var inlinePageContext by mutableStateOf<PageContext?>(null)

    /** Reload this placement with a local root selection. */
    fun setPlaceholderId(placeholderId: String?) {
        if (inlinePlaceholderId == placeholderId) return
        inlinePlaceholderId = placeholderId
    }

    /**
     * Height of this placement in dp instead of the campaign height; also reserved while the
     * content loads. A placement without content still collapses to zero. Null removes it.
     */
    fun setContentHeight(heightDp: Float?) {
        requestedHeight = heightDp
    }

    /** Called on the main thread each time this placement has loaded content to show. */
    fun setOnLoadedListener(listener: (() -> Unit)?) {
        onLoaded = listener
    }

    private var inlineRules by mutableStateOf<List<RtRule>?>(null)

    /** Reload this placement with recommendation rules; null omits rules from the request. */
    fun setRules(rules: List<RtRule>?) {
        val selection = rules?.toList()
        if (inlineRules == selection) return
        inlineRules = selection
    }

    fun init(pageContext: PageContext) {
        if (inlinePageContext == pageContext) return
        inlinePageContext = pageContext
    }

    private val xmlRecreation = InlineXmlRecreationBinding()
    private val inlineHeight = InlineXmlHeight()

    override fun onAttachedToWindow() {
        xmlRecreation.attach(this, xmlRecreationSelection())
        super.onAttachedToWindow()
    }

    override fun onDetachedFromWindow() {
        xmlRecreation.detach(this)
        super.onDetachedFromWindow()
    }

    internal fun xmlRecreationSelection() = InlineXmlSelection(false, InlineRecreationSelection(selector, inlinePageContext, inlineRules, inlinePlaceholderId))

    @Composable
    override fun Content() {
        val placementVersion = inlinePlacementVersion()
        val firstVersion = remember { placementVersion }
        // Context and rules changes replace the placement, including its request and impression.
        key(inlineRules, inlinePlaceholderId, inlinePageContext, placementVersion) {
            val pageContextProvider = remember {
                PageContextProvider().apply { inlinePageContext?.let(::provide) }
            }
            val loadedHeight = remember { mutableStateOf<InlineLoadedHeight?>(null) }
            HostHeight(loadedHeight)
            val recreation = rememberInlineXmlRecreationState(this@GravityInlineView, xmlRecreation, xmlRecreationSelection())
            GravityView(
                selector,
                inlinePlaceholderId,
                colorInt,
                cornerRadius,
                cornerRadiusTopStart,
                cornerRadiusTopEnd,
                cornerRadiusBottomStart,
                cornerRadiusBottomEnd,
                loaderLayoutResId,
                pageContextProvider,
                placementVersion,
                reloads = placementVersion != firstVersion,
                rules = inlineRules,
                recreation = recreation,
                // A rebound view reports only the load of its current page, rules and placeholder.
                onLoaded = { if (recreation.selection == xmlRecreationSelection().selection) onLoaded?.invoke() },
            ) {
                loadedHeight.value = it
                if (requestedHeight == null) inlineHeight.update(this@GravityInlineView, it.dp)
            }
        }
    }

    /** Reads the heights apart from [Content]: recomposing that on a load would reload a detached placement. */
    @Composable
    private fun HostHeight(loadedHeight: State<InlineLoadedHeight?>) {
        val requested = requestedHeight
        val loaded = loadedHeight.value
        val hasPage = inlinePageContext != null
        var overridden by remember { mutableStateOf(false) }
        LaunchedEffect(requested, loaded, hasPage) {
            if (requested != null && hasPage) {
                overridden = true
                inlineHeight.update(this@GravityInlineView, if (loaded?.isEmpty == true) 0.0 else requested.toDouble())
            } else if (overridden) {
                overridden = false
                inlineHeight.update(this@GravityInlineView, loaded?.dp)
            }
        }
    }
}

@Composable
private fun GravityView(
    selector: String,
    placeholderId: String?,
    colorInt: Int,
    cornerRadius: Float,
    cornerRadiusTopStart: Float,
    cornerRadiusTopEnd: Float,
    cornerRadiusBottomStart: Float,
    cornerRadiusBottomEnd: Float,
    loaderLayoutResId: Int,
    pageContextProvider: PageContextProvider,
    placementVersion: Long,
    reloads: Boolean,
    rules: List<RtRule>?,
    recreation: InlineRecreationEntry,
    onLoaded: () -> Unit,
    changeHeight: (InlineLoadedHeight) -> Unit,
) {
    var result by remember { mutableStateOf(recreation.snapshot()?.response) }
    var pageContext by remember { mutableStateOf(recreation.selection.page) }
    // A placement replaced by a user change shows its loader without waiting for the new request.
    var isLoading by remember { mutableStateOf(reloads && pageContext != null && recreation.snapshot() == null) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var request: kotlinx.coroutines.Job? by remember { mutableStateOf(null) }

    LaunchedEffect(selector, rules, recreation) {
        pageContextProvider.setListener {
            pageContext = it

            request?.cancel()
            request = scope.launch(Dispatchers.IO) {
                var sdk = GravitySDK.awaitInitializedInstance()
                var reloads = 0
                var loadedVersion: Long? = null
                var hasContent = false
                var visibility = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
                while (!sdk.loadInlineContent(
                    placementVersion = placementVersion,
                    mayReload = reloads++ < 2,
                    awaitActive = { view.awaitInlineAttachment() },
                    load = { identity ->
                        visibility = ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions()
                        loadedVersion = identity.inlineIdentityVersion
                        val saved = recreation.snapshot()?.takeIf { it.version == loadedVersion }
                        val cache = if (rules == null && placeholderId == null && GravitySDK.instance === sdk) sdk.getInlineViewCache(selector, it) else null
                        if (saved != null) {
                            visibility = recreation.singleVisibility
                            saved.response
                        } else if (cache != null) {
                            visibility = cache.singleVisibility
                            cache.content
                        } else {
                            withContext(Dispatchers.Main) { isLoading = true }
                            val response = sdk.getInlineContentBySelector(selector, it, rules, placeholderId)
                            if (rules == null && placeholderId == null) visibility = sdk.putInlineViewCache(selector, it, InlineViewCache(response, singleVisibility = visibility), identity).singleVisibility
                            response
                        }
                    },
                    loaded = { contentResponse ->
                        recreation.record(contentResponse, loadedVersion, visibility)
                        val campaign = contentResponse?.data?.firstOrNull()
                        val content = campaign.inlineRootContent(placeholderId)
                        val height = content?.variables?.frameUI?.container?.style?.size?.height
                        hasContent = content != null
                        result = contentResponse
                        isLoading = false
                        changeHeight(InlineLoadedHeight(if (content == null) 0.0 else height, isEmpty = content == null))
                    },
                    failed = { identity, _ ->
                        isLoading = false
                        changeHeight(InlineLoadedHeight(0.0, isEmpty = true))
                        if (rules == null && placeholderId == null) sdk.putInlineViewCache(selector, it, InlineViewCache(), identity)
                    },
                )) sdk = GravitySDK.instance
                if (hasContent) recreation.notifyInlineLoaded(onLoaded)
            }
        }

    }

    DisposableEffect(selector, rules, recreation) {
        onDispose {
            pageContextProvider.removeListener()
            request?.cancel()
        }
    }

    val shape = if (cornerRadius != -1f) RoundedCornerShape(cornerRadius) else RoundedCornerShape(
        topStart = cornerRadiusTopStart,
        topEnd = cornerRadiusTopEnd,
        bottomStart = cornerRadiusBottomStart,
        bottomEnd = cornerRadiusBottomEnd,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                color = Color(colorInt),
                shape = shape
            )
            .clip(shape),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalPresentationAnalytics provides recreation.productAnalytics, LocalAppFont provides rememberAppFont()) {
        val campaign = result?.data?.firstOrNull()
        val content = campaign.inlineRootContent(placeholderId)
        when {
            isLoading && loaderLayoutResId != -1 -> XmlLayoutCompose(layoutResId = loaderLayoutResId)
            campaign != null && content != null -> {
                val frameUi = content.variables?.frameUI
                val container = frameUi?.container
                val style = container?.style
                val padding = style?.padding
                val margin = style?.margin
                val horizontalAlignment =
                    style?.contentAlignment?.toHorizontalAlignment() ?: Alignment.CenterHorizontally
                val verticalAlignment =
                    style?.verticalAlignment?.toAlignment() ?: Alignment.TopCenter
                val cornerRadius = style?.cornerRadius?.dp ?: 0.dp
                val backgroundColor = style?.backgroundColor
                val backgroundImage = style?.backgroundImage
                val backgroundFit = style?.backgroundFit ?: ContentScale.Crop
                val context = LocalContext.current

                val scrollPosition = if (placeholderId != null) null else GravitySDK.instance.getInlineViewCache(
                    selector,
                    pageContext!!,
                )?.scrollPosition

                val impressionKey = recreation.impressionKey
                val currentIdentity = recreation.isCurrentIdentity()
                LaunchedEffect(content.contentId, impressionKey, currentIdentity) {
                    if (recreation.isCurrentIdentity() && recreation.claimImpression(impressionKey)) ContentEventService.instance.sendContentImpression(content, campaign)
                }

                InlineVisibleImpression(recreation, content, campaign) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .conditional(margin != null)
                        {
                            padding(
                                start = margin!!.left.dp,
                                top = margin.top.dp,
                                end = margin.right.dp,
                                bottom = margin.bottom.dp
                            )
                        }
                        .conditional(backgroundColor != null) {
                            background(
                                color = backgroundColor!!,
                            )
                        }
                        .clip(RoundedCornerShape(cornerRadius)),
                    contentAlignment = verticalAlignment
                ) {
                    if (backgroundImage != null) {
                        Image(
                            modifier = Modifier.fillMaxSize(),
                            painter = rememberAsyncImagePainter(model = backgroundImage),
                            contentDescription = null,
                            contentScale = backgroundFit,
                        )
                    }

                    val scrollState = rememberScrollState()
                    val scrollGrid = content.hasProductsGrid() && constraints.hasBoundedHeight
                    val hasWeightedSpacer = scrollGrid && content.variables?.elements.orEmpty().any { it.type == ElementType.SPACER }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .conditional(padding != null)
                            {
                                padding(
                                    start = padding!!.left.dp,
                                    top = padding.top.dp,
                                    end = padding.right.dp,
                                    bottom = padding.bottom.dp
                                )
                            }
                            .conditional(hasWeightedSpacer) { fillMaxHeight() }
                            .conditional(scrollGrid) { verticalScroll(scrollState) },
                        horizontalAlignment = horizontalAlignment
                    ) {
                        CompositionLocalProvider(
                            LocalScrollProvider provides ScrollProvider(
                                scrollPosition,
                                onScrollChanged = { scrollPosition ->
                                    if (placeholderId == null) GravitySDK.instance.updateInlineViewScrollPosition(
                                        selector,
                                        pageContext!!,
                                        scrollPosition,
                                    )
                                },
                            )
                        ) {
                            GravityElements(
                                content,
                                campaign,
                                onClickCallback = { onClickModel ->
                                    GravitySDK.instance.onClickHandler(
                                        onClickModel,
                                        content,
                                        campaign,
                                        context,
                                        acceptsClick = { recreation.isCurrentIdentity() },
                                    )
                                }
                            )
                        }
                    }
                }
                }
            }
        }
    }
    }
}
