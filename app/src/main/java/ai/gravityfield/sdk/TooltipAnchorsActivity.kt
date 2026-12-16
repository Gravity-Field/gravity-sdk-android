package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.ui.GravityAnchorCompose
import ai.gravityfield.gravity_sdk.ui.GravityInlineCompose
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Human-facing entry point; local cases never require credentials or an external connection. */
class TooltipAnchorsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text("Tooltip & anchors", style = MaterialTheme.typography.headlineSmall)
                    Text("Real campaign", style = MaterialTheme.typography.titleMedium)
                    Text("Homepage: anchor_test around inline_widget_qa. Uses the demo credentials from local.properties.")
                    Button(onClick = { startActivity(Intent(this@TooltipAnchorsActivity, RealTooltipActivity::class.java)) }) {
                        Text("Open real campaign")
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text("Local offline cases", style = MaterialTheme.typography.titleMedium)
                    Text("Choose a case, then tap Load. Drag the background to scroll, tap Close tooltip or tap outside. Rotate is available in every case.")
                    var viewHost by remember { mutableStateOf(false) }
                    Row {
                        Checkbox(viewHost, { viewHost = it })
                        Text("Use Android View host", Modifier.padding(top = 12.dp))
                    }
                    val cases = listOf(
                        "flip-top" to "Top edge — flip below",
                        "flip-bottom" to "Bottom edge — flip above",
                        "flip-left" to "Left edge — flip right",
                        "flip-right" to "Right edge — flip left",
                        "overflow" to "Long text — scroll tooltip body",
                        "follow" to "Scrolling list — follow the anchor",
                        "scroll" to "Scroll anchor off screen — hide & return",
                        "remove" to "Remove anchor — silent removal",
                        "gate" to "Same anchor — replace campaign",
                        "duplicates" to "Two anchors — recreate second while open, then close",
                        "queue" to "Different selector — queue second tooltip",
                        "body" to "Tap text body to close; Back closes tooltip",
                        "rtl" to "Toggle RTL alignment",
                        "presentation-lock" to "Lock presentation — wait for unlock",
                        "bottom" to "Close button, outside tap & rotation",
                        "backdrop" to "Backdrop — outside tap consumes touch",
                        "outside-disabled" to "Outside dismissal disabled",
                        "keyboard" to "Keyboard — reposition above input",
                        "open-step-no-close" to "Next step replaces tooltip — closeOnClick=false",
                        "open-step" to "Unsupported form input & modal next step",
                        "accessibility" to "Large text, RTL & accessibility dismissal",
                    )
                    cases.forEach { (scenario, label) ->
                        OutlinedButton(onClick = {
                            val target = if (scenario == "accessibility") AccessibleTooltipDemoActivity::class.java else TooltipDemoActivity::class.java
                            startActivity(Intent(this@TooltipAnchorsActivity, target)
                                .putExtra("scenario", scenario).putExtra("viewHost", viewHost || scenario == "keyboard"))
                        }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    }
                }
            }
        }
    }
}

class RealTooltipActivity : ComponentActivity() {
    private var sdkReady by mutableStateOf(false)
    private var inlineLoaded by mutableStateOf(false)
    private var status by mutableStateOf("Loading inline_widget_qa…")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val configured = BuildConfig.GRAVITY_DEMO_API_KEY.isNotBlank() && BuildConfig.GRAVITY_DEMO_SECTION.isNotBlank()
        if (configured) {
            GravitySDK.instance.errorReportingEnabled = false
            GravitySDK.initialize(this, BuildConfig.GRAVITY_DEMO_API_KEY, BuildConfig.GRAVITY_DEMO_SECTION, { event ->
                runOnUiThread {
                    if (event is ContentLoadEvent && event.campaign.selector == "inline_widget_qa") inlineLoaded = true
                    status = "${event.javaClass.simpleName}: ${event.campaign.selector.orEmpty()}"
                }
            }, logLevel=ai.gravityfield.gravity_sdk.utils.LogLevel.DEBUG)
            // The local playground sets a loopback proxy; the real campaign uses the SDK backend.
            GravitySDK.instance.setOptions(null, null, null)
            lifecycleScope.launch { GravitySDK.instance.resetUser();sdkReady=true }
        }
        setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text("Real tooltip campaign", style = MaterialTheme.typography.headlineSmall)
                    Text("Homepage · anchor_test → inline_widget_qa")
                    if (!configured) {
                        Text("Set gravity.demo.apiKey and gravity.demo.section in local.properties, then rebuild.")
                    } else if(!sdkReady) {
                        Text("Preparing demo session…")
                    } else {
                        Text(status, Modifier.padding(vertical = 12.dp))
                        val page = remember { PageContext(ContextType.HOMEPAGE, emptyList(), "homepage") }
                        GravityAnchorCompose(Modifier.fillMaxWidth().heightIn(min=48.dp), "anchor_test", page) { onReady ->
                            InlineAnchorReadiness(inlineLoaded,onReady)
                            GravityInlineCompose(Modifier.fillMaxWidth(), "inline_widget_qa", page,
                                loader = { CircularProgressIndicator() })
                        }
                        Spacer(Modifier.height(350.dp))
                        Text("Scroll to test the anchor. Back returns to local cases.")
                    }
                }
            }
        }
    }
}

@Composable
internal fun InlineAnchorReadiness(inlineLoaded:Boolean,onReady:()->Unit) {
    var readied by remember { mutableStateOf(false) }
    LaunchedEffect(inlineLoaded) {
        // Empty/error inline answers do not emit ContentLoadEvent.
        if(!inlineLoaded) kotlinx.coroutines.delay(3_000)
        if(!readied) { readied=true;onReady() }
    }
}
