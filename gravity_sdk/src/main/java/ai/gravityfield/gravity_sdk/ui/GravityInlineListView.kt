package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.models.internal.InlineListImpressions
import ai.gravityfield.gravity_sdk.utils.ContentEventService
import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.rememberAppFont
import ai.gravityfield.gravity_sdk.LocalScrollProvider
import ai.gravityfield.gravity_sdk.R
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.GravityLayoutWidth
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.internal.InlineViewCache
import ai.gravityfield.gravity_sdk.models.internal.ScrollProvider
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("UseKtx")
class GravityInlineListView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AbstractComposeView(context, attrs, defStyleAttr) {

    private val groupSelector: String
    private val colorInt: Int
    private val cornerRadius: Float
    private val cornerRadiusTopStart: Float
    private val cornerRadiusTopEnd: Float
    private val cornerRadiusBottomStart: Float
    private val cornerRadiusBottomEnd: Float
    private val loaderLayoutResId: Int

    init {
        // A temporary detach must keep the request and loaded content. The host lifecycle
        // still disposes the composition; detached stale requests wait for reattachment.
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val typedArray = context.obtainStyledAttributes(
            attrs,
            R.styleable.GravityInlineListView,
            defStyleAttr,
            0
        )
        groupSelector = typedArray.getString(R.styleable.GravityInlineListView_groupSelector)
            ?: throw Exception("GravitySDK: groupSelector must be provided to GravityInlineListView")
        colorInt = typedArray.getColor(
            R.styleable.GravityInlineListView_color,
            ContextCompat.getColor(context, android.R.color.transparent)
        )
        cornerRadius =
            typedArray.getDimension(R.styleable.GravityInlineListView_cornerRadius, -1f)
        cornerRadiusTopStart =
            typedArray.getDimension(R.styleable.GravityInlineListView_cornerRadiusTopStart, 0f)
        cornerRadiusTopEnd =
            typedArray.getDimension(R.styleable.GravityInlineListView_cornerRadiusTopEnd, 0f)
        cornerRadiusBottomStart =
            typedArray.getDimension(R.styleable.GravityInlineListView_cornerRadiusBottomStart, 0f)
        cornerRadiusBottomEnd =
            typedArray.getDimension(R.styleable.GravityInlineListView_cornerRadiusBottomEnd, 0f)
        loaderLayoutResId =
            typedArray.getResourceId(R.styleable.GravityInlineListView_loaderLayout, -1)
        typedArray.recycle()
    }

    private var placementPageContext by mutableStateOf<PageContext?>(null)
    private var inlineRules by mutableStateOf<List<RtRule>?>(null)

    /** Reload this placement with recommendation rules; null omits rules from the request. */
    private var resetCachedImpressions = false

    fun setRules(rules: List<RtRule>?) {
        if (inlineRules != rules) resetCachedImpressions = true
        inlineRules = rules?.toList()
    }

    fun init(pageContext: PageContext) {
        if (placementPageContext != null && placementPageContext != pageContext) resetCachedImpressions = true
        placementPageContext = pageContext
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

    internal fun xmlRecreationSelection() = InlineXmlSelection(true, InlineRecreationSelection(groupSelector, placementPageContext, inlineRules))

    @Composable
    override fun Content() {
        val placementVersion = inlinePlacementVersion()
        val firstVersion = remember { placementVersion }
        // A new rules selection starts a fresh placement without the previous request or content.
        key(groupSelector, inlineRules, placementPageContext, placementVersion) {
            val pageContextProvider = remember { PageContextProvider().apply { placementPageContext?.let(::provide) } }
            GravityListView(
                groupSelector,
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
                recreation = rememberInlineXmlRecreationState(this@GravityInlineListView, xmlRecreation, xmlRecreationSelection()),
                resetCachedImpressions = resetCachedImpressions,
                onImpressionsAdopted = { resetCachedImpressions = false },
            ) {
                inlineHeight.update(this@GravityInlineListView, it)
            }
        }
    }
}

@Composable
private fun GravityListView(
    groupSelector: String,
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
    resetCachedImpressions: Boolean,
    onImpressionsAdopted: () -> Unit,
    changeHeight: (Double?) -> Unit,
) {
    var items by remember { mutableStateOf(recreation.snapshot()?.let { inlineListItems(it.response) }) }
    var pageContext by remember { mutableStateOf(recreation.selection.page) }
    // A placement replaced by a user change shows its loader without waiting for the new request.
    var isLoading by remember { mutableStateOf(reloads && pageContext != null && recreation.snapshot() == null) }
    var cardImpressions by remember { mutableStateOf(recreation.listImpressions) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var request: kotlinx.coroutines.Job? by remember { mutableStateOf(null) }

    LaunchedEffect(groupSelector, rules, recreation) {
        pageContextProvider.setListener {
            pageContext = it

            request?.cancel()
            request = scope.launch(Dispatchers.IO) {
                var sdk = GravitySDK.awaitInitializedInstance()
                var reloads = 0
                var pendingImpressions = InlineListImpressions()
                var loadedVersion: Long? = null
                var resetVisibleImpressions = false
                while (!sdk.loadInlineContent(
                    placementVersion = placementVersion,
                    mayReload = reloads++ < 2,
                    awaitActive = { view.awaitInlineAttachment() },
                    load = { identity ->
                        pendingImpressions = InlineListImpressions()
                        resetVisibleImpressions = false
                        loadedVersion = identity.inlineIdentityVersion
                        val saved = recreation.snapshot()?.takeIf { it.version == loadedVersion }
                        val cache = if (rules == null && GravitySDK.instance === sdk) sdk.getInlineListViewCache(groupSelector, it) else null
                        if (saved != null) {
                            pendingImpressions = recreation.listImpressions
                            saved.response
                        } else if (cache != null) {
                            pendingImpressions = if (resetCachedImpressions) InlineListImpressions() else cache.listImpressions
                            if (resetCachedImpressions) {
                                resetVisibleImpressions = true
                                sdk.putInlineListViewCache(groupSelector, it, cache.copy(listImpressions = pendingImpressions), identity)
                            }
                            cache.content
                        } else {
                            withContext(Dispatchers.Main) { isLoading = true }
                            val response = sdk.getInlineContentByGroupSelector(groupSelector, it, rules)
                            if (rules == null) sdk.putInlineListViewCache(groupSelector, it, InlineViewCache(response, listImpressions = pendingImpressions), identity)
                            response
                        }
                    },
                    loaded = { contentResponse ->
                        if (resetVisibleImpressions) contentResponse?.registerInlineVisibleImpressions(list = true, reset = true)
                        recreation.record(contentResponse, loadedVersion, list = true)
                        recreation.listImpressions = pendingImpressions
                        cardImpressions = pendingImpressions
                        onImpressionsAdopted()
                        isLoading = false
                        items = inlineListItems(contentResponse)
                        changeHeight(if (items.isNullOrEmpty()) 0.0 else null)
                    },
                    failed = { identity, _ ->
                        isLoading = false
                        changeHeight(0.0)
                        if (rules == null) sdk.putInlineListViewCache(groupSelector, it, InlineViewCache(), identity)
                    },
                )) sdk = GravitySDK.instance
            }
        }
    }

    DisposableEffect(groupSelector, rules, recreation) {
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
        when {
            isLoading && loaderLayoutResId != -1 -> XmlLayoutCompose(layoutResId = loaderLayoutResId)
            items != null -> {
                val scrollPosition = GravitySDK.instance.getInlineListViewCache(
                    groupSelector,
                    pageContext!!,
                )?.scrollPosition

                CompositionLocalProvider(
                    LocalScrollProvider provides ScrollProvider(
                        scrollPosition,
                        onScrollChanged = { scrollPosition ->
                            GravitySDK.instance.updateInlineListViewScrollPosition(
                                groupSelector,
                                pageContext!!,
                                scrollPosition,
                            )
                        },
                    )
                ) {
                    ItemListView(items!!, cardImpressions, recreation)
                }
            }
        }
    }
}

private fun inlineListItems(response: ai.gravityfield.gravity_sdk.network.ContentResponse?): List<InlineListViewItem> =
    response?.data.orEmpty().flatMap { campaign ->
        campaign.inlineListRootContents().map { InlineListViewItem(campaign, it) }
    }.sortedBy { (it.content.variables?.get("index") as? Number)?.toInt() ?: 0 }

private data class InlineListViewItem(
    val campaign: Campaign,
    val content: CampaignContent,
)

@Composable
private fun ItemListView(
    items: List<InlineListViewItem>,
    cardImpressions: InlineListImpressions,
    recreation: InlineRecreationEntry,
) {
    val scrollProvider = LocalScrollProvider.current
    val listState = rememberLazyListState(
        scrollProvider?.scrollPosition?.index ?: 0,
        scrollProvider?.scrollPosition?.offset ?: 0
    )

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .drop(1)
            .distinctUntilChanged()
            .collect { isScrolling ->
                if (!isScrolling) {
                    val index = listState.firstVisibleItemIndex
                    val offset = listState.firstVisibleItemScrollOffset
                    scrollProvider?.changeScroll(index, offset)
                }
            }
    }

    LazyRow(
        modifier = Modifier,
        state = listState,
    ) {
        items(items.size) { index ->
            val item = items[index]
            CompositionLocalProvider(LocalPresentationAnalytics provides cardImpressions.productAnalytics("$index:${item.content.contentId}"), LocalAppFont provides rememberAppFont()) {
            InlineListCardImpressions(cardImpressions, "$index:${item.content.contentId}",
                onImpression = { if (listEventConfigured(item.content, item.content.variables?.onImpression)) ContentEventService.instance.sendContentImpression(item.content, item.campaign) },
                onVisible = { if (listEventConfigured(item.content, item.content.variables?.onVisibleImpression)) ContentEventService.instance.sendInlineListVisibleImpression(item.content, item.campaign) },
                canNotify = { recreation.isCurrentIdentity() }) {
                ItemView(item, recreation)
            }
            }
        }
    }
}

@Composable
private fun ItemView(
    item: InlineListViewItem,
    recreation: InlineRecreationEntry,
) {
    val campaign = item.campaign
    val content = item.content
    val frameUi = content.variables?.frameUI
    val container = frameUi?.container
    val style = container?.style
    val width = style?.size?.width
    val height = style?.size?.height
    val layoutWidth = style?.layoutWidth
    val padding = style?.padding
    val shape = RoundedCornerShape(style?.cornerRadius?.dp ?: 0.dp)
    val backgroundColor = style?.backgroundColor ?: MaterialTheme.colorScheme.surface
    val horizontalAlignment =
        style?.contentAlignment?.toHorizontalAlignment() ?: Alignment.CenterHorizontally
    val verticalArrangement =
        style?.verticalAlignment?.toVerticalArrangement() ?: Arrangement.Top
    val backgroundImage = style?.backgroundImage
    val backgroundFit = style?.backgroundFit ?: ContentScale.Crop
    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .conditional(width != null) {
                width(width!!.dp)
            }
            .conditional(height != null) {
                height(height!!.dp)
            }
            .conditional(layoutWidth == GravityLayoutWidth.MATCH_PARENT) {
                width(configuration.screenWidthDp.dp)
            }
            .background(
                color = backgroundColor,
                shape = shape
            )
            .clip(shape),
        contentAlignment = Alignment.TopStart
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
            horizontalAlignment = horizontalAlignment,
            verticalArrangement = verticalArrangement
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

private fun listEventConfigured(content: CampaignContent, action: ai.gravityfield.gravity_sdk.models.ContentActionModel?): Boolean =
    action != null && action.action != ai.gravityfield.gravity_sdk.models.Action.UNKNOWN && content.events?.any { it.type == action.action } == true
