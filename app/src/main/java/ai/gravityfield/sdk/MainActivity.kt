package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.AddToCartEvent
import ai.gravityfield.gravity_sdk.models.CampaignContent
import ai.gravityfield.gravity_sdk.models.CancelEvent
import ai.gravityfield.gravity_sdk.models.ContentCloseEvent
import ai.gravityfield.gravity_sdk.models.ContentImpressionEngagement
import ai.gravityfield.gravity_sdk.models.ContentImpressionEvent
import ai.gravityfield.gravity_sdk.models.ContentLoadEvent
import ai.gravityfield.gravity_sdk.models.ContentVisibleImpressionEvent
import ai.gravityfield.gravity_sdk.models.ContextType
import ai.gravityfield.gravity_sdk.models.CopyEvent
import ai.gravityfield.gravity_sdk.models.CustomEvent
import ai.gravityfield.gravity_sdk.models.FollowDeeplinkEvent
import ai.gravityfield.gravity_sdk.models.FollowUrlEvent
import ai.gravityfield.gravity_sdk.models.FollowUrlType
import ai.gravityfield.gravity_sdk.models.PageContext
import ai.gravityfield.gravity_sdk.models.ProductClickEvent
import ai.gravityfield.gravity_sdk.models.ProductImpressionEvent
import ai.gravityfield.gravity_sdk.models.RequestPushEvent
import ai.gravityfield.gravity_sdk.models.Slot
import ai.gravityfield.gravity_sdk.models.TrackingEvent
import ai.gravityfield.gravity_sdk.models.assistant.AssistantAccess
import ai.gravityfield.gravity_sdk.models.assistant.AssistantResume
import ai.gravityfield.gravity_sdk.models.assistant.AssistantSettings
import ai.gravityfield.gravity_sdk.models.assistant.AssistantTrafficType
import ai.gravityfield.gravity_sdk.network.Campaign
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import ai.gravityfield.gravity_sdk.ui.product_view_builder.LegacyProductViewBuilder
import ai.gravityfield.gravity_sdk.utils.LogLevel
import ai.gravityfield.sdk.ui.theme.GravitySDKTheme
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GRAVITY_DEMO_API_KEY.isBlank() || BuildConfig.GRAVITY_DEMO_SECTION.isBlank()) {
            setContent {
                GravitySDKTheme {
                    Text("Set gravity.demo.apiKey and gravity.demo.section in local.properties to start the demo.")
                }
            }
            return
        }
        val legacyProductViewBuilder = object : LegacyProductViewBuilder {
            override fun createView(
                context: Context,
                slot: Slot,
                content: CampaignContent,
                campaign: Campaign,
            ): View {
                return ProductView(context, slot)
            }
        }
        ReviewPromptCoordinator.initialize(this, legacyProductViewBuilder)
        GravitySDK.initialize(
            this,
            apiKey = BuildConfig.GRAVITY_DEMO_API_KEY,
            section = BuildConfig.GRAVITY_DEMO_SECTION,
            gravityEventCallback = ::handleTrackingEvent,
            productViewBuilder = ReviewPromptCoordinator.integration.productViewBuilder,
            productFilter = ::checkSlotValid,
            logLevel = LogLevel.DEBUG,
            inAppPreparation = ReviewPromptCoordinator.integration.preparation(),
        )
        GravitySDK.instance.setAssistantProductBlockBuilder(AssistantProductBlockBuilderImpl())
        GravitySDK.instance.setAssistantActionHandler(AssistantActionHandlerImpl)
        GravitySDK.instance.setAssistantSettings(
            AssistantSettings(
                selector = "assistant_sdk_gate",
                access = AssistantAccess.Guest,
                resume = AssistantResume(enabled = true),
                dialogsListEnabled = true,
                copyEnabled = true,
                trafficType = AssistantTrafficType.Test,
            )
        )
        AssistantEntrySession.load()

        enableEdgeToEdge()
        setContent {
            GravitySDKTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(top = 32.dp)
                                .verticalScroll(rememberScrollState())
                                .align(Alignment.TopCenter)
                        ) {
                            val context = LocalContext.current
                            ShowContentButton(
                                onClick = {
                                    GravitySDK.instance.trackView(
                                        pageContext = PageContext(
                                            type = ContextType.SEARCH,
                                            data = listOf("prodcutId"),
                                            location = "search"
                                        ),
                                        activityContext = context,
                                    )
                                },
                            ) {
                                Text(text = "Track view")
                            }

                            ShowContentButton(
                                onClick = {
                                    GravitySDK.instance.triggerEvent(
                                        events = listOf(
                                            CustomEvent(
                                                type = "tapbar_clicked",
                                                name = "tapbar_clicked",
                                            )
                                        ),
                                        pageContext = PageContext(
                                            type = ContextType.HOMEPAGE,
                                            data = emptyList(),
                                            location = "homepage"
                                        ),
                                        activityContext = context
                                    )
                                },
                            ) {
                                Text(text = "Trigger event")
                            }

                            ShowContentButton(
                                onClick = {
                                    GravitySDK.instance.triggerEvent(
                                        events = listOf(
                                            AddToCartEvent(
                                                value = 99.99,
                                                productId = "sku-123",
                                                quantity = 1,
                                                customProps = mapOf("list" to "search"),
                                                eventTime = Date(),
                                            )
                                        ),
                                        pageContext = PageContext(
                                            type = ContextType.HOMEPAGE,
                                            data = emptyList(),
                                            location = "homepage"
                                        ),
                                        activityContext = context
                                    )
                                },
                            ) {
                                Text(text = "Trigger event with customProps")
                            }

                            ShowContentButton(
                                onClick = {
                                    lifecycleScope.launch {
                                        val response = GravitySDK.instance.getContentBySelector(
                                            selector = "sdk_cart_reco",
                                            pageContext = PageContext(
                                                type = ContextType.CART,
                                                data = listOf(),
                                                location = "homepage"
                                            ),
                                        )
                                        Log.d("GravitySDK", "response: $response")
                                    }
                                },
                            ) {
                                Text(text = "Get content by selector")
                            }

                            UserIdentityExample()
                            ShowContentButton(onClick = {
                                context.startActivity(Intent(context, HeadlessCampaignActivity::class.java))
                            }) {
                                Text("App-rendered campaign")
                            }

                            AbVariantButton()

                            ShowContentButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(
                                            context,
                                            InlineDemoActivity::class.java,
                                        )
                                    )
                                },
                            ) {
                                Text(text = "Show RecyclerView with InlineView")
                            }

                            ShowContentButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(
                                            context,
                                            InlineListDemoActivity::class.java,
                                        )
                                    )
                                },
                            ) {
                                Text(text = "Show RecyclerView with InlineListView")
                            }

                            ShowContentButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(
                                            context,
                                            ReviewPromptTestConsoleActivity::class.java,
                                        )
                                    )
                                },
                            ) {
                                Text(text = "Review Prompt Test Console")
                            }

                            ShowContentButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(
                                            context,
                                            AssistantDemoActivity::class.java,
                                        )
                                    )
                                },
                            ) {
                                Text(text = "Assistant demo")
                            }

                            GravityInlineCompose(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(300.dp)
                                    .background(color = Color(0xFFF9F9F9)),
                                selector = "homepage_inline_banner",
                                pageContext = PageContext(
                                    type = ContextType.HOMEPAGE,
                                    data = emptyList(),
                                    location = "homepage",
                                ),
                                loader = { CircularProgressIndicator() }
                            )
                        }
                    }
                }

                // Renders the review form opened by the real, automatic in-app pipeline
                // (ReviewPromptCoordinator.integration.productViewBuilder's "Оставить отзыв"
                // button), not only the one opened from the test console.
                ReviewPromptCoordinator.reviewFormSku?.let { sku ->
                    ReviewFormDialog(
                        sku = sku,
                        onDismiss = { ReviewPromptCoordinator.reviewFormSku = null },
                        onSubmit = { rating, comment ->
                            ReviewPromptCoordinator.didSubmitReview(sku, rating, comment)
                            ReviewPromptCoordinator.reviewFormSku = null
                        },
                    )
                }
            }
        }
    }

    private fun checkSlotValid(slot: Slot): Boolean {
        return /*slot.item.price != "82990"*/ true
    }

    private fun handleTrackingEvent(event: TrackingEvent) {
        when (event) {
            is CancelEvent -> {
                event.content
                event.campaign
            }

            is ContentCloseEvent -> {
                event.content
                event.campaign
            }

            is ContentImpressionEvent -> {
                event.content
                event.campaign
            }

            is ContentLoadEvent -> {
                event.content
                event.campaign
            }

            is ContentVisibleImpressionEvent -> {
                event.content
                event.campaign
            }

            is CopyEvent -> {
                event.copiedValue
                event.content
                event.campaign
            }

            is FollowDeeplinkEvent -> {
                event.deeplink
                event.content
                event.campaign
            }

            is FollowUrlEvent -> {
                val i = if (event.type == FollowUrlType.WEBVIEW) {
                    Intent(this, WebViewActivity::class.java)
                        .apply { putExtra(WebViewActivity.EXTRA_URL, event.url) }
                } else {
                    Intent(Intent.ACTION_VIEW, event.url.toUri())
                }
                startActivity(i)
            }

            is ProductImpressionEvent -> {
                event.slot
                event.content
                event.campaign
            }

            is ProductClickEvent -> {
                event.slot
                event.content
                event.campaign
            }

            is RequestPushEvent -> {
                event.content
                event.campaign
            }
        }
    }
}

@Composable
fun ShowContentButton(
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        modifier = Modifier
            .padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 4.dp)
            .defaultMinSize(minHeight = 48.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF7F56D9)
        ),
    ) {
        content()
    }
}

/**
 * Own rendering with an A/B parameter: reads an arbitrary key of the campaign
 * variables (here "ab_button_color") from rawVariables, applies it to this
 * button and reports the impression, since the SDK shows nothing itself.
 */
@Composable
fun AbVariantButton() {
    val scope = rememberCoroutineScope()
    var color by remember { mutableStateOf<Color?>(null) }

    ShowContentButton(
        onClick = {
            scope.launch {
                val response = GravitySDK.instance.getContentBySelectorWithDetails(
                    selector = "homepage_inline_banner",
                    pageContext = PageContext(
                        type = ContextType.HOMEPAGE,
                        data = emptyList(),
                        location = "homepage"
                    ),
                ) ?: return@launch
                Log.d("GravitySDK", "raw response: ${response.json}")
                val campaign = response.data.data.firstOrNull() ?: return@launch
                val content =
                    campaign.payload.firstOrNull()?.contents?.firstOrNull() ?: return@launch

                val hex = content.variables?.valueOf<String>("ab_button_color") ?: return@launch
                color = runCatching { Color(hex.toColorInt()) }.getOrNull() ?: return@launch
                GravitySDK.instance.sendContentEngagement(
                    ContentImpressionEngagement(
                        content,
                        campaign
                    )
                )
            }
        },
    ) {
        Box(
            modifier = Modifier
                .padding(end = 8.dp)
                .height(16.dp)
                .fillMaxWidth(0.1f)
                .background(color ?: Color.White)
        )
        Text(text = "A/B parameter from rawVariables")
    }
}
