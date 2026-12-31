package top.hyperpad.touch.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.hyperpad.touch.R
import top.hyperpad.touch.data.InstalledApp
import top.hyperpad.touch.data.ScopeConfig
import top.hyperpad.touch.ui.component.ConfirmDialog
import top.hyperpad.touch.ui.component.GlassLazyPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 单个应用的作用域设置页：标题为应用名称，行为分组含作用域开关与非作用域回退。 */
@Composable
fun AppDetailScreen(
    activity: ComponentActivity,
    state: MainUiState,
    app: InstalledApp,
    onBack: () -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = state.scopeConfig
    val entry = scope.entry(app.pkg)
    var showStockConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { state.refreshScope() }

    GlassLazyPageScaffold(
        title = app.label,
        listState = listState,
        includeNavBarBottomInset = true,
        navigationIcon = { TopBackButton(onClick = onBack) },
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
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = app.pkg,
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                    if (app.pkg == ScopeConfig.RECOMMENDED_PACKAGE) RecommendedTag()
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.scope_behavior_group),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        CheckboxPreference(
                            title = stringResource(R.string.scope_scope_behavior_title),
                            checked = entry.enabled,
                            onCheckedChange = { state.setAppScopeEnabled(app.pkg, it) },
                            checkboxLocation = CheckboxLocation.End,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        OverlayDropdownPreference(
                            title = stringResource(R.string.scope_fallback_title),
                            items = listOf(
                                stringResource(R.string.scope_fallback_casual),
                                stringResource(R.string.scope_fallback_stock),
                            ),
                            selectedIndex = if (entry.fallback == ScopeConfig.FALLBACK_STOCK) 1 else 0,
                            enabled = !entry.enabled,
                            onSelectedIndexChange = { index ->
                                if (index == 1) {
                                    if (entry.fallback != ScopeConfig.FALLBACK_STOCK) showStockConfirm = true
                                } else {
                                    state.setAppFallback(app.pkg, ScopeConfig.FALLBACK_CASUAL)
                                }
                            },
                        )
                    }
                }
            }

            item {
                Text(
                    text = stringResource(R.string.scope_hint),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                )
            }
        }
    }

    ConfirmDialog(
        show = showStockConfirm,
        title = stringResource(R.string.stock_confirm_title),
        message = stringResource(R.string.stock_confirm_message),
        confirmText = stringResource(R.string.stock_confirm_ok),
        dismissText = stringResource(R.string.stock_confirm_cancel),
        onDismiss = { showStockConfirm = false },
        onConfirm = {
            showStockConfirm = false
            state.setAppFallback(app.pkg, ScopeConfig.FALLBACK_STOCK)
        },
    )
}
