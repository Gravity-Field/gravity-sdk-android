package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.rememberAppFont
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.RtRule
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.gravity_elements.GravityElements
import ai.gravityfield.gravity_sdk.utils.ContentEventService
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Inline content with optional recommendation rules. */
@Composable
fun GravityInlineCompose(
    modifier: Modifier, selector: String, pageContext: PageContext,
    loader: (@Composable () -> Unit)?, rules: List<RtRule>?,
) = GravityInlineCompose(modifier, selector, pageContext, loader, rules, placeholderId = null)

/** Select a root locally by placeholder; changing the selection reloads this placement. */
@Composable
fun GravityInlineCompose(
    modifier: Modifier, selector: String, pageContext: PageContext,
    loader: (@Composable () -> Unit)?, rules: List<RtRule>? = null, placeholderId: String?,
) {
    val placementVersion = inlinePlacementVersion()
    key(selector, pageContext, rules, placeholderId, placementVersion) {
        InlineComposePlacement(modifier, selector, pageContext, loader, rules, placeholderId, contentHeight = null, onLoaded = null, placementVersion)
    }
}

/**
 * [onLoaded] is called on the main thread each time this placement has loaded content to show.
 * [contentHeight] replaces the campaign height and is also reserved while the content loads;
 * a placement without content still collapses to zero.
 */
@Composable
fun GravityInlineCompose(
    modifier: Modifier, selector: String, pageContext: PageContext,
    loader: (@Composable () -> Unit)?, rules: List<RtRule>? = null, placeholderId: String? = null,
    onLoaded: (() -> Unit)?, contentHeight: Dp? = null,
) {
    val placementVersion = inlinePlacementVersion()
    key(selector, pageContext, rules, placeholderId, placementVersion) {
        InlineComposePlacement(modifier, selector, pageContext, loader, rules, placeholderId, contentHeight, onLoaded, placementVersion)
    }
}

@Composable
fun GravityInlineCompose(
    modifier: Modifier, selector: String, pageContext: PageContext,
    loader: (@Composable () -> Unit)?,
) = GravityInlineCompose(modifier, selector, pageContext, loader, rules = null)

@Composable
private fun InlineComposePlacement(
    modifier: Modifier,
    selector: String,
    pageContext: PageContext,
    loader: (@Composable () -> Unit)?,
    rules: List<RtRule>?,
    placeholderId: String?,
    contentHeight: Dp?,
    onLoaded: (() -> Unit)?,
    placementVersion: Long,
) {
    val latestOnLoaded by rememberUpdatedState(onLoaded)
    val recreation = rememberInlineRecreationState(selector, pageContext, rules, placeholderId)
    var campaign by remember { mutableStateOf(recreation.snapshot()?.response?.data?.firstOrNull()) }
    var isLoading by remember { mutableStateOf(recreation.snapshot() == null) }
    val restoredContent = campaign.inlineRootContent(placeholderId)
    var changedHeight by remember {
        mutableStateOf(if (recreation.snapshot() != null && restoredContent == null) 0.0
            else restoredContent?.variables?.frameUI?.container?.style?.size?.height)
    }
    var isEmpty by remember { mutableStateOf(recreation.snapshot() != null && restoredContent == null) }

    LaunchedEffect(selector, rules, recreation) {
        if (recreation.snapshot() == null) campaign = null

        var sdk = GravitySDK.awaitInitializedInstance()
        var reloads = 0
        withContext(Dispatchers.IO) {
            var loadedVersion: Long? = null
            var hasContent = false
            while (!sdk.loadInlineContent(
                placementVersion = placementVersion,
                mayReload = reloads++ < 2,
                load = { identity ->
                    loadedVersion = identity.inlineIdentityVersion
                    val saved = recreation.snapshot()?.takeIf { it.version == loadedVersion }
                    if (saved != null) saved.response else sdk.getInlineContentBySelector(selector, pageContext, rules, placeholderId)
                },
                loaded = { result ->
                    recreation.record(result, loadedVersion)
                    isLoading = false
                    campaign = result?.data?.firstOrNull()
                    val content = campaign.inlineRootContent(placeholderId)
                    val height = content?.variables?.frameUI?.container?.style?.size?.height
                    hasContent = content != null
                    isEmpty = content == null
                    if (content == null) {
                        changedHeight = 0.0
                    } else if (height != null) {
                        changedHeight = height
                    }
                },
                failed = { _, _ ->
                    isLoading = false
                    isEmpty = true
                    changedHeight = 0.0
                },
            )) sdk = GravitySDK.instance
            if (hasContent) recreation.notifyInlineLoaded { latestOnLoaded?.invoke() }
        }
    }

    val height = if (contentHeight != null && !isEmpty) contentHeight else changedHeight?.dp
    Box(
        modifier = Modifier
            .conditional(height != null) {
                height(height!!)
            }
            .then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalPresentationAnalytics provides recreation.productAnalytics, LocalAppFont provides rememberAppFont()) {
        val content = campaign.inlineRootContent(placeholderId)

        when {
            isLoading && loader != null -> loader()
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

                val impressionKey = recreation.impressionKey
                val currentIdentity = recreation.isCurrentIdentity()
                LaunchedEffect(impressionKey, currentIdentity) {
                    if (recreation.isCurrentIdentity() && recreation.claimImpression(impressionKey)) ContentEventService.instance.sendContentImpression(content, campaign!!)
                }

                InlineVisibleImpression(recreation, content, campaign!!) {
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
                    contentAlignment = verticalAlignment,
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
                        GravityElements(
                            content,
                            campaign!!,
                            onClickCallback = { onClickModel ->
                                GravitySDK.instance.onClickHandler(
                                    onClickModel,
                                    content,
                                    campaign!!,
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
