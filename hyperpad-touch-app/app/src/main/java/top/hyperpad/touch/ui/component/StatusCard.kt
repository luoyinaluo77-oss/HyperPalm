package top.hyperpad.touch.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private enum class MarkStyle { CHECK, DASH, EXCLAM }

/**
 * 模块状态卡：未就绪(红) / 已停用(琥珀) / 运行中(绿)。
 * 整卡可点刷新；大图形 offset 到右下角被卡片圆角裁切（LSPosed/KSU 同款视觉）。
 */
@Composable
fun StatusCard(
    ready: Boolean,
    paused: Boolean,
    dark: Boolean,
    title: String,
    version: String,
    detail: String,
    hint: String,
    onClick: () -> Unit,
) {
    val container = when {
        paused -> if (dark) Color(0xFF3E2F1B) else Color(0xFFFFF0DB)
        !ready -> if (dark) Color(0xFF310808) else Color(0xFFF8E2E2)
        dark -> Color(0xFF1F3D26)
        else -> Color(0xFFDFFAE4)
    }
    val markColor = when {
        paused -> if (dark) Color(0xFFFFC069) else Color(0xFFE8940B)
        !ready -> if (dark) Color(0xFFE5646C) else Color(0xFFF72727)
        dark -> Color(0xFF4ADE80)
        else -> Color(0xFF36D167)
    }
    val titleColor = if (dark) Color.White else Color(0xFF111111)
    val subtitleColor = titleColor.copy(alpha = 0.62f)
    val mark = when {
        paused -> MarkStyle.DASH
        !ready -> MarkStyle.EXCLAM
        else -> MarkStyle.CHECK
    }

    Card(
        modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = container),
        onClick = onClick,
        showIndication = true,
        pressFeedbackType = PressFeedbackType.Sink,
    ) {
        Box(modifier = Modifier.fillMaxWidth().heightIn(min = 128.dp)) {
            Box(
                modifier = Modifier.matchParentSize().offset(x = 27.dp, y = 31.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                StatusMark(style = mark, color = markColor)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                )
                Spacer(Modifier.height(4.dp))
                Text(text = version, fontSize = 14.sp, color = subtitleColor)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = detail,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = subtitleColor,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = hint,
                    fontSize = 12.sp,
                    color = titleColor.copy(alpha = 0.58f),
                )
            }
        }
    }
}

@Composable
private fun StatusMark(style: MarkStyle, color: Color) {
    Canvas(modifier = Modifier.size(110.dp)) {
        val stroke = size.minDimension * 0.085f
        val r = (size.minDimension - stroke) / 2f
        val c = Offset(size.minDimension / 2f, size.minDimension / 2f)
        drawCircle(color = color, radius = r, center = c, style = Stroke(width = stroke))
        val p = Path()
        when (style) {
            MarkStyle.CHECK -> {
                p.moveTo(size.width * 0.30f, size.height * 0.53f)
                p.lineTo(size.width * 0.44f, size.height * 0.67f)
                p.lineTo(size.width * 0.72f, size.height * 0.37f)
            }
            MarkStyle.DASH -> {
                p.moveTo(size.width * 0.32f, size.height * 0.50f)
                p.lineTo(size.width * 0.68f, size.height * 0.50f)
            }
            MarkStyle.EXCLAM -> {
                p.moveTo(size.width * 0.50f, size.height * 0.30f)
                p.lineTo(size.width * 0.50f, size.height * 0.56f)
            }
        }
        drawPath(
            path = p,
            color = color,
            style = Stroke(width = stroke * 1.05f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        if (style == MarkStyle.EXCLAM) {
            drawCircle(
                color = color,
                radius = stroke * 0.62f,
                center = Offset(size.width * 0.50f, size.height * 0.72f),
            )
        }
    }
}
