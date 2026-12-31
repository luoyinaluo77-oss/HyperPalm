package top.hyperpad.touch.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.hyperpad.touch.R
import top.hyperpad.touch.data.SystemProbe
import top.hyperpad.touch.ui.component.AboutValueRow
import top.hyperpad.touch.ui.component.GlassLazyPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 关于页：依次为「外观」分组、「开发者」分组、「模块信息」分组（版本信息卡片与
 * 使用与声明 / GitHub / 第三方许可卡片）。
 */
@Composable
fun AboutScreen(
    activity: ComponentActivity,
    state: MainUiState,
    onOpenDev: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onOpenThirdPartyLicenses: () -> Unit,
) {
    val listState = rememberLazyListState()
    val appVersion = remember(activity) { SystemProbe.localDeviceInfo(activity).appVersion }
    val moduleVersion = state.probe?.moduleVersion ?: stringResource(R.string.about_placeholder)
    val githubUrl = stringResource(R.string.about_github_link)

    val themeItems = listOf(
        stringResource(R.string.theme_mode_system),
        stringResource(R.string.theme_mode_light),
        stringResource(R.string.theme_mode_dark),
    )
    val navStyleItems = listOf(
        stringResource(R.string.nav_style_standard),
        stringResource(R.string.nav_style_floating),
    )

    fun openGithub() {
        if (githubUrl.isBlank() || !githubUrl.startsWith("https://")) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(githubUrl)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(activity, R.string.about_open_link_failed, Toast.LENGTH_SHORT).show()
        }
    }

    GlassLazyPageScaffold(
        title = stringResource(R.string.tab_about),
        listState = listState,
    ) { contentPadding, _ ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxHeight()
                .scrollEndHaptic()
                .overScrollVertical(),
            contentPadding = contentPadding,
            overscrollEffect = null,
        ) {
            item {
                SmallTitle(
                    text = stringResource(R.string.section_appearance),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        OverlayDropdownPreference(
                            title = stringResource(R.string.theme_mode_title),
                            items = themeItems,
                            selectedIndex = state.themeMode,
                            onSelectedIndexChange = { state.updateThemeMode(it) },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        OverlayDropdownPreference(
                            title = stringResource(R.string.nav_style_title),
                            items = navStyleItems,
                            selectedIndex = state.navStyle.ordinal,
                            onSelectedIndexChange = { index ->
                                NavStyle.entries.getOrNull(index)?.let(state::updateNavStyle)
                            },
                        )
                    }
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.section_developer),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    ArrowPreference(
                        title = stringResource(R.string.dev_entry_title),
                        summary = stringResource(R.string.dev_entry_summary),
                        onClick = onOpenDev,
                    )
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.section_module_info),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        AboutValueRow(
                            title = stringResource(R.string.about_row_module_version),
                            value = moduleVersion,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        AboutValueRow(
                            title = stringResource(R.string.about_row_app_version),
                            value = appVersion,
                        )
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Column {
                        ArrowPreference(
                            title = stringResource(R.string.disclaimer_title),
                            summary = stringResource(R.string.disclaimer_entry_summary),
                            onClick = onOpenDisclaimer,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.about_github_title),
                            summary = githubUrl,
                            onClick = ::openGithub,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.about_third_party_licenses),
                            onClick = onOpenThirdPartyLicenses,
                        )
                    }
                }
            }
        }
    }
}
