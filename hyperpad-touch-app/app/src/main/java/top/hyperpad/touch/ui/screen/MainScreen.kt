package top.hyperpad.touch.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import top.hyperpad.touch.R
import top.hyperpad.touch.ui.component.DeviceInfoCard
import top.hyperpad.touch.ui.component.GlassLazyPageScaffold
import top.hyperpad.touch.ui.component.SectionTitleMargin
import top.hyperpad.touch.ui.component.StatusCard
import top.hyperpad.touch.ui.theme.isDarkTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.icon.symbol.CallOutMenu
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.menu.OverlayIconDropdownMenu
import top.yukonga.miuix.kmp.popup.OverlayDropdownPopup
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val BehaviorCardGap = 12.dp

@Composable
fun MainScreen(
    activity: ComponentActivity,
    state: MainUiState,
) {
    val listState = rememberLazyListState()
    val dark = isDarkTheme()
    val probe = state.probe

    val ready = probe != null && probe.rootOk && probe.moduleInstalled &&
        !probe.moduleDisabled && !probe.halUnsupported && probe.halPatched && probe.palmdRunning
    val paused = probe != null && probe.rootOk && probe.moduleInstalled && probe.moduleDisabled

    // 服务状态文案（状态卡标题）
    val statusTitle = when {
        probe == null -> stringResource(R.string.status_title_checking)
        !probe.rootOk -> stringResource(R.string.status_title_no_root)
        !probe.moduleInstalled -> stringResource(R.string.status_title_no_module)
        probe.moduleDisabled -> stringResource(R.string.status_title_paused)
        probe.halUnsupported -> stringResource(R.string.status_title_unsupported)
        !probe.halPatched || !probe.palmdRunning -> stringResource(R.string.status_title_degraded)
        else -> stringResource(R.string.status_title_ready)
    }

    val detail = when {
        probe == null -> stringResource(R.string.status_detail_checking)
        !probe.rootOk -> stringResource(R.string.status_detail_no_root)
        !probe.moduleInstalled -> stringResource(
            R.string.status_detail_no_module_fmt,
            checkMark(probe.halPatched),
            checkMark(probe.palmdRunning),
        )
        probe.moduleDisabled -> stringResource(R.string.status_detail_paused)
        probe.halUnsupported -> stringResource(R.string.status_detail_unsupported)
        !probe.halPatched || !probe.palmdRunning -> stringResource(
            R.string.status_detail_degraded_fmt,
            checkMark(probe.halPatched),
            checkMark(probe.palmdRunning),
        )
        else -> stringResource(R.string.status_detail_ready)
    }

    val localDevice = remember(activity) {
        top.hyperpad.touch.data.SystemProbe.localDeviceInfo(activity)
    }
    val appVersion = (probe?.device ?: localDevice).appVersion
    val moduleVersion = probe?.moduleVersion ?: appVersion
    val versionText = stringResource(R.string.status_version_fmt, moduleVersion)

    val filterItems = listOf(
        stringResource(R.string.filter_mode_rule),
    )
    val filterModeLabel = filterItems.getOrNull(state.filterMode) ?: filterItems.first()
    val filterModeSummary = when (state.filterMode) {
        0 -> stringResource(R.string.filter_mode_rule_summary)
        else -> null
    }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    val lowLockDis = probe?.lowLockDis == true
    val canToggleLockDis = probe != null && probe.rootOk && probe.moduleInstalled &&
        !probe.halUnsupported && ready && !state.toggling && !state.restarting && !state.togglingLockDis

    // 过滤服务总开关状态与文案
    val canToggle = probe != null && probe.rootOk && probe.moduleInstalled &&
        !probe.halUnsupported && !state.toggling && !state.restarting && !state.togglingLockDis
    val serviceOn = ready
    val switchSummary = when {
        probe == null -> stringResource(R.string.service_switch_checking)
        !probe.rootOk -> stringResource(R.string.service_switch_no_root)
        !probe.moduleInstalled -> stringResource(R.string.service_switch_no_module)
        probe.halUnsupported -> stringResource(R.string.service_switch_unsupported)
        state.toggling -> stringResource(R.string.service_switch_working)
        serviceOn -> stringResource(R.string.service_switch_on)
        probe.moduleDisabled -> stringResource(R.string.service_switch_off)
        else -> stringResource(R.string.service_switch_degraded)
    }

    // 原生菜单项点击：先提示“正在重启…”，再异步重启；完成后由 MainUiState 弹出结果 Toast
    val onRestartClick: (String) -> Unit = { mode ->
        if (!state.restarting && !state.toggling) {
            Toast.makeText(activity, R.string.restart_button_running, Toast.LENGTH_SHORT).show()
            state.restartService(mode)
        }
    }

    GlassLazyPageScaffold(
        title = stringResource(R.string.app_name),
        listState = listState,
        largeTitleFontWeight = FontWeight(460),
        actions = {
            // 刷新按钮：原生 Miuix 图标下拉菜单（全部重启 / 仅重启过滤进程 / 仅重启 HAL）
            val restartItems = if (!ready) {
                listOf(
                    DropdownItem(
                        text = stringResource(R.string.restart_sheet_disabled),
                        enabled = false,
                    )
                )
            } else {
                listOf(
                    DropdownItem(
                        text = stringResource(R.string.restart_option_all_title),
                        summary = stringResource(R.string.restart_option_all_desc),
                        enabled = !state.restarting,
                        onClick = { onRestartClick("all") },
                    ),
                    DropdownItem(
                        text = stringResource(R.string.restart_option_palmd_title),
                        summary = stringResource(R.string.restart_option_palmd_desc),
                        enabled = !state.restarting,
                        onClick = { onRestartClick("palmd") },
                    ),
                    DropdownItem(
                        text = stringResource(R.string.restart_option_hal_title),
                        summary = stringResource(R.string.restart_option_hal_desc),
                        enabled = !state.restarting,
                        onClick = { onRestartClick("hal") },
                    ),
                )
            }
            OverlayIconDropdownMenu(
                entry = DropdownEntry(items = restartItems),
                content = {
                    Symbol(
                        symbol = MiuixIcons.Symbol.Refresh,
                        contentDescription = stringResource(R.string.action_restart),
                        tint = colorScheme.onBackground,
                    )
                },
            )
        },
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
                Box(modifier = Modifier.fillMaxWidth()) {
                    StatusCard(
                        ready = ready,
                        paused = paused,
                        dark = dark,
                        title = statusTitle,
                        version = versionText,
                        detail = detail,
                        hint = stringResource(R.string.status_hint_refresh),
                        onClick = { state.refresh() },
                    )
                }
            }

            // 过滤服务总开关
            item {
                SmallTitle(
                    text = stringResource(R.string.section_behavior),
                    insideMargin = SectionTitleMargin,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = stringResource(R.string.service_switch_title),
                        summary = switchSummary,
                        startAction = {
                            Symbol(
                                symbol = MiuixIcons.Symbol.Tune,
                                modifier = Modifier.padding(end = 6.dp),
                                contentDescription = stringResource(R.string.service_switch_title),
                                tint = colorScheme.onBackground,
                            )
                        },
                        checked = serviceOn,
                        enabled = canToggle,
                        onCheckedChange = { state.setServiceEnabled(it) },
                    )
                }
            }

            // 过滤模式与笔尖灵敏度增强
            item {
                Card(modifier = Modifier.padding(top = BehaviorCardGap).fillMaxWidth()) {
                    Column {
                        // Miuix OverlayDropdownPreference 右侧值与 CallOutMenu 符号固定为 14sp + 10x16 Light，
                        // 在标题与摘要同屏的卡片行中偏小；这里复用 BasicComponent 与原生 OverlayDropdownPopup。
                        BasicComponent(
                            title = stringResource(R.string.filter_mode_title),
                            summary = filterModeSummary,
                            holdDownState = filterMenuExpanded,
                            onClick = { filterMenuExpanded = true },
                            endActions = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = filterModeLabel,
                                        fontSize = 15.sp,
                                        color = colorScheme.onSurfaceVariantActions,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Symbol(
                                        symbol = MiuixIcons.Symbol.CallOutMenu,
                                        contentDescription = null,
                                        tint = colorScheme.onSurfaceVariantActions,
                                    )
                                }
                                OverlayDropdownPopup(
                                    entry = DropdownEntry(
                                        items = filterItems.mapIndexed { idx, label ->
                                            DropdownItem(
                                                text = label,
                                                selected = idx == state.filterMode,
                                                onClick = { state.updateFilterMode(idx) },
                                            )
                                        },
                                    ),
                                    show = filterMenuExpanded,
                                    onDismiss = { filterMenuExpanded = false },
                                    maxHeight = null,
                                    dropdownColors = DropdownDefaults.dropdownColors(),
                                    renderInRootScaffold = true,
                                )
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = colorScheme.dividerLine,
                        )
                        SwitchPreference(
                            title = stringResource(R.string.lockdis_title),
                            summary = stringResource(
                                if (lowLockDis) R.string.lockdis_on_summary
                                else R.string.lockdis_off_summary
                            ),
                            checked = if (serviceOn) lowLockDis else false,
                            enabled = canToggleLockDis,
                            onCheckedChange = { state.setLowLockDis(it) },
                        )
                    }
                }
            }

            item {
                SmallTitle(
                    text = stringResource(R.string.section_device),
                    insideMargin = SectionTitleMargin,
                )
                val info = probe?.device ?: localDevice
                DeviceInfoCard(info = info)
            }
        }
    }
}

private fun checkMark(ok: Boolean): String = if (ok) "✓" else "✗"
