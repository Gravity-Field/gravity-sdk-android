package ai.gravityfield.gravity_sdk.ui.gravity_elements

import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.extensions.conditional
import ai.gravityfield.gravity_sdk.models.Element
import ai.gravityfield.gravity_sdk.models.GravityContentAlignment
import ai.gravityfield.gravity_sdk.models.GravityLayoutWidth
import ai.gravityfield.gravity_sdk.models.Item
import ai.gravityfield.gravity_sdk.models.OnClickModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

@Composable
internal fun GravityText(
    element: Element,
    onClickCallback: (model: OnClickModel) -> Unit,
    item: Item? = null,
) {
    val text = if (item != null) item.values[element.text] else element.text

    val style = element.style
    val width = style.size?.width
    val height = style.size?.height
    val layoutWidth = style.layoutWidth

    val textStyle = TextStyle(
        color = style.textColor ?: Color.Unspecified,
        fontSize = style.fontSize ?: TextUnit.Unspecified,
        fontWeight = style.fontWeight ?: FontWeight.Normal
    )

    val textAlign = when (style.contentAlignment) {
        GravityContentAlignment.START -> TextAlign.Start
        GravityContentAlignment.CENTER -> TextAlign.Center
        GravityContentAlignment.END -> TextAlign.End
        else -> null
    }

    val marginValues = if (style.margin != null)
        PaddingValues(
            start = style.margin.left.dp,
            top = style.margin.top.dp,
            end = style.margin.right.dp,
            bottom = style.margin.bottom.dp
        )
    else PaddingValues()

    val paddingValues = if (style.padding != null)
        PaddingValues(
            start = style.padding.left.dp,
            top = style.padding.top.dp,
            end = style.padding.right.dp,
            bottom = style.padding.bottom.dp
        )
    else PaddingValues()

    Text(
        modifier = Modifier
            .padding(marginValues)
            .conditional(width != null) {
                width(width!!.dp)
            }
            .conditional(height != null) {
                height(height!!.dp)
            }
            .conditional(layoutWidth == GravityLayoutWidth.MATCH_PARENT) {
                fillMaxWidth()
            }
            .conditional(element.onClick != null) {
                clickable(role=if(item != null) Role.Button else null) { onClickCallback.invoke(element.onClick!!) }
            }
            .padding(paddingValues),
        text = text ?: "",
        textAlign = textAlign,
        style = textStyle,
        fontFamily = LocalAppFont.current
    )
}
