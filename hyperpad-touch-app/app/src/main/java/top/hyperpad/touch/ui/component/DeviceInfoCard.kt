package top.hyperpad.touch.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.hyperpad.touch.data.DeviceInfo
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

/** 设备信息卡片。 */
@Composable
fun DeviceInfoCard(info: DeviceInfo) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            InfoRow("设备型号", info.model)
            RowDivider()
            InfoRow("系统版本", info.osVersion)
            RowDivider()
            InfoRow("内核版本", info.kernel)
            RowDivider()
            InfoRow("Root 管理器", info.rootManager)
            RowDivider()
            InfoRow("屏幕", info.screen)
            RowDivider()
            InfoRow("应用版本", info.appVersion)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    BasicComponent(
        title = label,
        endActions = {
            Text(
                text = value,
                color = colorScheme.onSurfaceVariantSummary,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                style = MiuixTheme.textStyles.body2.copy(
                    fontFeatureSettings = "tnum",
                ),
            )
        },
    )
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = colorScheme.dividerLine,
    )
}
