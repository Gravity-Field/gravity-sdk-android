package ai.gravityfield.gravity_sdk.ui

import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextBlock
import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextSpan
import ai.gravityfield.gravity_sdk.utils.Logger
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

private const val TAG = "AssistantRichText"
private const val URL_TAG = "url"

private val LinkColor = Color(0xFF6941C6)

/** Assistant answer text; links open outside the app without closing the chat. */
@Composable
internal fun AssistantRichText(
    blocks: List<AssistantTextBlock>,
    style: TextStyle,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is AssistantTextBlock.Paragraph -> SpansText(spans = block.spans, style = style)

                is AssistantTextBlock.BulletList -> ListItems(
                    items = block.items.map { "•" to it },
                    style = style,
                )

                is AssistantTextBlock.OrderedList -> ListItems(
                    items = block.items.mapIndexed { index, item ->
                        "${block.start + index}${block.delimiter}" to item
                    },
                    style = style,
                )
            }
        }
    }
}

@Composable
private fun ListItems(
    items: List<Pair<String, List<AssistantTextSpan>>>,
    style: TextStyle,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { (marker, spans) ->
            Row {
                Text(text = marker, style = style)
                Spacer(modifier = Modifier.width(6.dp))
                SpansText(spans = spans, style = style)
            }
        }
    }
}

@Composable
private fun SpansText(
    spans: List<AssistantTextSpan>,
    style: TextStyle,
) {
    val text = remember(spans) { spans.toAnnotatedString() }
    if (spans.none { it.url != null }) {
        Text(text = text, style = style)
        return
    }

    val uriHandler = LocalUriHandler.current
    ClickableText(
        text = text,
        style = style,
        onClick = { offset ->
            val url = text.getStringAnnotations(URL_TAG, offset, offset).firstOrNull()?.item
                ?: return@ClickableText
            try {
                uriHandler.openUri(url)
            } catch (e: Exception) {
                Logger.i(TAG, "No app to open the link: ${e.javaClass.simpleName}")
            }
        },
    )
}

private fun List<AssistantTextSpan>.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    for (span in this@toAnnotatedString) {
        val start = length
        append(span.text)
        addStyle(
            SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                color = if (span.url != null) LinkColor else Color.Unspecified,
                textDecoration = if (span.url != null) TextDecoration.Underline else null,
            ),
            start,
            length,
        )
        span.url?.let { addStringAnnotation(URL_TAG, it, start, length) }
    }
}
