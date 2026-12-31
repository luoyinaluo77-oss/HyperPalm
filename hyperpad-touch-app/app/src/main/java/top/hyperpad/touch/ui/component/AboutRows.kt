package top.hyperpad.touch.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

/**
 * 关于页信息行：左侧标题 + 右侧值（只读，用于版本类信息）。
 * 启用等宽表格数字（tnum）并右对齐，保证多行版本号垂直对齐。
 */
@Composable
fun AboutValueRow(title: String, value: String) {
    BasicComponent(
        title = title,
        endActions = {
            Text(
                text = value.trim(),
                color = colorScheme.onSurfaceVariantSummary,
                fontSize = 14.sp,
                maxLines = 1,
                textAlign = TextAlign.End,
                style = MiuixTheme.textStyles.body2.copy(
                    fontFeatureSettings = "tnum",
                ),
            )
        },
    )
}

/** 关于页文本行：主标题 + 下方小字说明；onClick 非空时整行可点击。 */
@Composable
fun AboutTextRow(title: String, summary: String, onClick: (() -> Unit)?) {
    BasicComponent(
        title = title,
        summary = summary,
        onClick = onClick,
    )
}
