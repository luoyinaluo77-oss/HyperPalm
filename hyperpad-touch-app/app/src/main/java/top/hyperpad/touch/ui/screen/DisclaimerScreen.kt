package top.hyperpad.touch.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.hyperpad.touch.R
import top.hyperpad.touch.ui.component.GlassScrollPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 使用与声明二级页：接地与防断触、免责与恢复（含可复制命令）、常见问题。 */
@Composable
fun DisclaimerScreen(
    activity: ComponentActivity,
    onBack: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val emergencyCmd = stringResource(R.string.disclaimer_emergency_cmd)

    fun copyEmergencyCommand() {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("force_off", emergencyCmd))
        Toast.makeText(activity, R.string.disclaimer_emergency_copied, Toast.LENGTH_SHORT).show()
    }

    GlassScrollPageScaffold(
        title = stringResource(R.string.disclaimer_title),
        scrollState = scrollState,
        navigationIcon = { TopBackButton(onClick = onBack) },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .verticalScroll(scrollState)
                .padding(contentPadding),
        ) {
            SmallTitle(
                text = stringResource(R.string.terms_section_grounding),
                insideMargin = SectionTitleMargin,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.terms_grounding_intro),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(14.dp))
                    GroundingItem(
                        title = stringResource(R.string.terms_grounding_1_title),
                        body = stringResource(R.string.terms_grounding_1_body),
                    )
                    Spacer(Modifier.height(12.dp))
                    GroundingItem(
                        title = stringResource(R.string.terms_grounding_2_title),
                        body = stringResource(R.string.terms_grounding_2_body),
                    )
                    Spacer(Modifier.height(12.dp))
                    GroundingItem(
                        title = stringResource(R.string.terms_grounding_3_title),
                        body = stringResource(R.string.terms_grounding_3_body),
                    )
                    Spacer(Modifier.height(12.dp))
                    GroundingItem(
                        title = stringResource(R.string.terms_grounding_4_title),
                        body = stringResource(R.string.terms_grounding_4_body),
                    )
                }
            }

            SmallTitle(
                text = stringResource(R.string.terms_section_disclaimer),
                insideMargin = SectionTitleMargin,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    Text(
                        text = stringResource(R.string.terms_disclaimer_body),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = colorScheme.dividerLine,
                    )
                    Text(
                        text = stringResource(R.string.terms_recovery_body),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                    BasicComponent(
                        title = stringResource(R.string.disclaimer_emergency_copy_title),
                        onClick = ::copyEmergencyCommand,
                        bottomAction = {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = emergencyCmd,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                        },
                    )
                }
            }

            SmallTitle(
                text = stringResource(R.string.terms_section_faq),
                insideMargin = SectionTitleMargin,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    FaqItem(
                        question = stringResource(R.string.terms_faq_1_q),
                        answer = stringResource(R.string.terms_faq_1_a),
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = colorScheme.dividerLine,
                    )
                    FaqItem(
                        question = stringResource(R.string.terms_faq_2_q),
                        answer = stringResource(R.string.terms_faq_2_a),
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = colorScheme.dividerLine,
                    )
                    FaqItem(
                        question = stringResource(R.string.terms_faq_3_q),
                        answer = stringResource(R.string.terms_faq_3_a),
                    )
                }
            }
        }
    }
}

@Composable
private fun GroundingItem(title: String, body: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 20.sp,
            color = colorScheme.onSurface,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = body,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun FaqItem(question: String, answer: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Text(
            text = question,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 21.sp,
            color = colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = answer,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}
