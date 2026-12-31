package top.hyperpad.touch.ui.onboarding

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import top.hyperpad.touch.data.NoticePreferences

/**
 * 启动协议宿主：首次启动需同意协议后才挂载主界面（避免提前触发 su 探测）；
 * 预览模式下同意/取消仅关闭覆盖层，不写入持久化状态。
 */
@Composable
fun OnboardingHost(
    activity: ComponentActivity,
    noticePreferences: NoticePreferences,
    content: @Composable (onPreviewNotices: () -> Unit) -> Unit,
) {
    var accepted by rememberSaveable { mutableStateOf(noticePreferences.disclaimerAccepted) }
    var previewing by rememberSaveable { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        if (accepted) {
            content { previewing = true }
        }
        if (!accepted || previewing) {
            AgreementScreen(
                onAgree = {
                    if (previewing) {
                        previewing = false
                    } else {
                        noticePreferences.setDisclaimerAccepted()
                        accepted = true
                    }
                },
                onCancel = {
                    if (previewing) {
                        previewing = false
                    } else {
                        activity.finishAndRemoveTask()
                    }
                },
            )
        }
    }
}
