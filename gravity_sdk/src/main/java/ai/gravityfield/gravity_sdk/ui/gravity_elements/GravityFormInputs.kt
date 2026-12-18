package ai.gravityfield.gravity_sdk.ui.gravity_elements

import ai.gravityfield.gravity_sdk.LocalAppFont
import ai.gravityfield.gravity_sdk.forms.*
import ai.gravityfield.gravity_sdk.models.*
import ai.gravityfield.gravity_sdk.utils.ParseUtils
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalFormSession = compositionLocalOf<FormSession?> { null }
internal val LocalFormOwner = compositionLocalOf<Any?> { null }

private fun Modifier.formMargin(s: Style) = s.margin?.let { padding(start=it.left.dp, end=it.right.dp,top=it.top.dp,bottom=it.bottom.dp) } ?: this

@Composable internal fun GravityTextInput(element: Element, session: FormSession) {
    val input = element.formInput ?: return
    val s = element.style
    val value = session.state[input.attributeName] as? String ?: ""
    val hint = input.minLength?.let(FormText::minimumHint)
    val counter = input.maxLength?.takeIf { input.showCounter }?.let { "${FormText.count(value)}/$it" }
    var modifier = Modifier.formMargin(s)
    modifier = s.size?.width?.let { modifier.width(it.dp) } ?: modifier.fillMaxWidth()
    s.size?.height?.let { modifier = modifier.height(it.dp) }
    val owner=LocalFormOwner.current
    val description = listOfNotNull(hint,counter).joinToString(", ")
    Column(modifier) {
        var box = Modifier.fillMaxWidth().clip(RoundedCornerShape((s.cornerRadius ?: 0.0).dp))
            .background(s.backgroundColor ?: Color.Transparent)
        if(s.size?.height != null) box = box.weight(1f)
        val p = s.padding
        box = if(p == null) box else box.padding(start=p.left.dp,end=p.right.dp,top=p.top.dp,bottom=p.bottom.dp)
        BasicTextField(
            value=value,
            onValueChange={ session.edit(input.attributeName,FormText.limit(it,input.maxLength)) },
            enabled=!session.finished && session.owner === owner,
            singleLine=false,
            cursorBrush=androidx.compose.ui.graphics.SolidColor(s.textStyle?.color ?: s.textColor ?: MaterialTheme.colorScheme.onSurface),
            modifier=box.semantics { if(session.isSubmitting) disabled(); contentDescription=input.placeholder ?: ""; if(description.isNotEmpty()) stateDescription=description },
            textStyle=TextStyle(color=s.textStyle?.color ?: s.textColor ?: MaterialTheme.colorScheme.onSurface,fontSize=s.textStyle?.fontSize ?: s.fontSize ?: 16.sp,fontWeight=s.textStyle?.fontWeight ?: s.fontWeight ?: FontWeight.Normal,fontFamily=LocalAppFont.current),
            decorationBox={ inner -> Box(contentAlignment=Alignment.TopStart) { if(value.isEmpty()) Text(input.placeholder ?: "",fontFamily=LocalAppFont.current); inner() } },
        )
        if(hint != null || counter != null) FormSupportingText(hint,counter)
    }

}

@Composable private fun FormSupportingText(hint: String?, counter: String?) {
    val style=MaterialTheme.typography.bodySmall.copy(fontFamily=LocalAppFont.current)
    val measurer=rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val needed=listOfNotNull(hint,counter).sumOf {measurer.measure(it,style=style,softWrap=false).size.width}
        if(needed <= constraints.maxWidth) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(hint ?: "",style=style);Text(counter ?: "",style=style)
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                if(hint != null) Text(hint,Modifier.fillMaxWidth(),style=style)
                if(counter != null) Text(counter,Modifier.fillMaxWidth(),style=style,textAlign=TextAlign.End)
            }
        }
    }
}

@Composable internal fun GravityRating(element: Element, session: FormSession, onClick: (OnClickModel)->Unit) {
    val input=element.formInput ?: return
    val style=element.formStyle["rating"] as? Map<*, *>
    val size=ParseUtils.parseDimension(style?.get("itemSize"))?.takeIf { it >= 0 }?.let(ParseUtils::parseLayoutDimension) ?: 36.0
    val spacing=ParseUtils.parseDimension(style?.get("itemSpacing"))?.takeIf { it >= 0 }?.let(ParseUtils::parseLayoutDimension) ?: 8.0
    val selectedColor=ParseUtils.parseColor(style?.get("selectedColor")) ?: Color(0xFFF5A623)
    val unselectedColor=ParseUtils.parseColor(style?.get("unselectedColor")) ?: Color(0xFFD9D9D9)
    val value=(session.state[input.attributeName] as? Number)?.toDouble() ?: 0.0
    val enabled=!session.isSubmitting && !session.finished && session.owner === LocalFormOwner.current
    Row(Modifier.formMargin(element.style),horizontalArrangement=Arrangement.spacedBy(spacing.dp)) {
        input.options.forEach { option ->
            val chosen=option.value <= value
            Canvas(Modifier.size(size.dp).semantics { contentDescription="Оценка ${option.value} из 5"; selected=chosen }.clickable(enabled=enabled,role=Role.Button) {
                session.edit(input.attributeName,option.value)
                option.onClick?.let(onClick)
            }) {
                val path=Path()
                val radius=minOf(this.size.width,this.size.height)/2f
                repeat(10) { index ->
                    val angle=-Math.PI/2+index*Math.PI/5
                    val r=if(index%2==0) radius else radius*0.45f
                    val x=this.size.width/2+r*kotlin.math.cos(angle).toFloat()
                    val y=this.size.height/2+r*kotlin.math.sin(angle).toFloat()
                    if(index==0) path.moveTo(x,y) else path.lineTo(x,y)
                }
                path.close()
                drawPath(path,if(chosen) selectedColor else unselectedColor)
            }
        }
    }
}
