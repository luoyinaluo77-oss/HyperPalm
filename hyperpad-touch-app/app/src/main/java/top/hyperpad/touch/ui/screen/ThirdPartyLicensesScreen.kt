package top.hyperpad.touch.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.hyperpad.touch.R
import top.hyperpad.touch.ui.component.GlassScrollPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 第三方许可二级页：展示开源组件与算法参考致谢，点击跳转对应仓库。 */
@Composable
fun ThirdPartyLicensesScreen(
    activity: ComponentActivity,
    onBack: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val miuixUrl = stringResource(R.string.third_party_miuix_url)
    val mumuUrl = stringResource(R.string.third_party_mumu_url)
    val trazoUrl = stringResource(R.string.third_party_trazo_url)

    fun openUrl(url: String) {
        if (url.isBlank() || !url.startsWith("https://")) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
        }
    }

    GlassScrollPageScaffold(
        title = stringResource(R.string.about_third_party_licenses),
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
                text = stringResource(R.string.third_party_section_libraries),
                insideMargin = SectionTitleMargin,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                RepoEntryRow(
                    name = stringResource(R.string.third_party_miuix_name),
                    license = stringResource(R.string.third_party_miuix_license),
                    desc = stringResource(R.string.third_party_miuix_desc),
                    url = miuixUrl,
                    onClick = { openUrl(miuixUrl) },
                )
            }

            SmallTitle(
                text = stringResource(R.string.third_party_section_references),
                insideMargin = SectionTitleMargin,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column {
                    RepoEntryRow(
                        name = stringResource(R.string.third_party_mumu_name),
                        license = null,
                        desc = stringResource(R.string.third_party_mumu_desc),
                        url = mumuUrl,
                        onClick = { openUrl(mumuUrl) },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = colorScheme.dividerLine,
                    )
                    RepoEntryRow(
                        name = stringResource(R.string.third_party_trazo_name),
                        license = null,
                        desc = stringResource(R.string.third_party_trazo_desc),
                        url = trazoUrl,
                        onClick = { openUrl(trazoUrl) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RepoEntryRow(
    name: String,
    license: String?,
    desc: String,
    url: String,
    onClick: () -> Unit,
) {
    BasicComponent(
        endActions = {
            Symbol(
                symbol = MiuixIcons.Symbol.ChevronForward,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariantSummary,
            )
        },
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            if (license != null) {
                Badge(
                    modifier = Modifier.padding(start = 8.dp),
                    containerColor = colorScheme.primary.copy(alpha = 0.12f),
                    contentColor = colorScheme.primary,
                ) {
                    Text(
                        text = license,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = desc,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = url,
            fontSize = 12.sp,
            color = colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
