package top.hyperpad.touch.ui.screen

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.hyperpad.touch.R
import top.hyperpad.touch.data.AppListLoader
import top.hyperpad.touch.data.InstalledApp
import top.hyperpad.touch.data.ScopeConfig
import top.hyperpad.touch.ui.component.ConfirmDialog
import top.hyperpad.touch.ui.component.GlassLazyPageScaffold
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Clear
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.menu.OverlayIconDropdownMenu
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun RecommendedTag(modifier: Modifier = Modifier) {
    Badge(
        modifier = modifier.padding(start = 8.dp),
        containerColor = colorScheme.primary.copy(alpha = 0.12f),
        contentColor = colorScheme.primary,
    ) {
        Text(
            text = stringResource(R.string.scope_recommended),
            fontSize = 11.sp,
        )
    }
}

@Composable
fun TopBackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Symbol(
            symbol = MiuixIcons.Symbol.Back,
            contentDescription = null,
            tint = colorScheme.onBackground,
        )
    }
}

@Composable
fun ScopeListScreen(
    activity: ComponentActivity,
    state: MainUiState,
    onOpenApp: (InstalledApp) -> Unit,
) {
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    val coroutineScope = rememberCoroutineScope()
    val probe = state.probe
    val scope = state.scopeConfig
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(AppListLoader.loadCached(activity)) }
    var refreshing by remember { mutableStateOf(false) }
    var showBulkDialog by remember { mutableStateOf(false) }
    var bulkTarget by remember { mutableStateOf(ScopeConfig.FALLBACK_CASUAL) }

    fun refreshApps() {
        if (refreshing) return
        refreshing = true
        state.refreshScope()
        coroutineScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    AppListLoader.refresh(
                        context = activity,
                        pm = activity.packageManager,
                        selfPkg = activity.packageName,
                        forceReloadLabels = true,
                    )
                }.getOrNull()
            }
            if (loaded != null) apps = loaded
            refreshing = false
        }
    }

    LaunchedEffect(Unit) {
        state.refreshScope()
        val refreshed = withContext(Dispatchers.IO) {
            runCatching {
                AppListLoader.refresh(
                    context = activity,
                    pm = activity.packageManager,
                    selfPkg = activity.packageName,
                )
            }.getOrNull()
        }
        if (refreshed != null) {
            apps = refreshed
        } else if (apps == null) {
            apps = emptyList()
        }
    }

    val showSystem = state.showSystemApps
    val showUser = state.showUserApps
    val filtered = remember(apps, query, showSystem, showUser, scope) {
        val all = apps.orEmpty()
        val typeFiltered = all.filter { app ->
            (app.isSystem && showSystem) || (!app.isSystem && showUser)
        }
        val matched = if (query.isBlank()) {
            typeFiltered
        } else {
            typeFiltered.filter {
                it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
            }
        }
        // 完整规则模式（作用域内）统一置顶，组内保持推荐应用在最前与原有名称顺序
        val (inScope, others) = matched.partition { scope.entry(it.pkg).enabled }
        inScope + others
    }

    val scopeGlobal = scope.global
    val ready = probe != null && probe.rootOk && probe.moduleInstalled &&
        !probe.moduleDisabled && !probe.halUnsupported && probe.halPatched && probe.palmdRunning
    val canToggle = probe != null && probe.rootOk && probe.moduleInstalled &&
        !probe.halUnsupported && !state.toggling && !state.restarting && !state.togglingLockDis
    val canToggleGlobal = probe != null && probe.rootOk && probe.moduleInstalled && !probe.halUnsupported
    val switchSummary = when {
        probe == null -> stringResource(R.string.service_switch_checking)
        !probe.rootOk -> stringResource(R.string.service_switch_no_root)
        !probe.moduleInstalled -> stringResource(R.string.service_switch_no_module)
        probe.halUnsupported -> stringResource(R.string.service_switch_unsupported)
        state.toggling -> stringResource(R.string.service_switch_working)
        ready -> stringResource(R.string.service_switch_on)
        probe.moduleDisabled -> stringResource(R.string.service_switch_off)
        else -> stringResource(R.string.service_switch_degraded)
    }

    GlassLazyPageScaffold(
        title = stringResource(R.string.scope_title),
        listState = listState,
        actions = {
            // 调整按钮（滑杆）：Miuix 顶栏图标下拉菜单，批量设置全部非作用域应用的 fallback
            val adjustEntry = DropdownEntry(
                items = listOf(
                    DropdownItem(
                        text = stringResource(R.string.scope_adjust_all_stock),
                        enabled = !scopeGlobal,
                        onClick = {
                            bulkTarget = ScopeConfig.FALLBACK_STOCK
                            showBulkDialog = true
                        },
                    ),
                    DropdownItem(
                        text = stringResource(R.string.scope_adjust_all_casual),
                        enabled = !scopeGlobal,
                        onClick = {
                            bulkTarget = ScopeConfig.FALLBACK_CASUAL
                            showBulkDialog = true
                        },
                    ),
                )
            )
            OverlayIconDropdownMenu(
                entry = adjustEntry,
                enabled = apps != null,
            ) {
                Symbol(
                    symbol = MiuixIcons.Symbol.Tune,
                    contentDescription = stringResource(R.string.scope_menu_adjust),
                    tint = colorScheme.onBackground,
                )
            }
            // 溢出按钮（三点圆圈）：多选菜单，按系统应用 / 用户应用筛选列表
            val filterEntry = DropdownEntry(
                items = listOf(
                    DropdownItem(
                        text = stringResource(R.string.scope_filter_system),
                        selected = state.showSystemApps,
                        onClick = { state.updateShowSystemApps(!state.showSystemApps) },
                    ),
                    DropdownItem(
                        text = stringResource(R.string.scope_filter_user),
                        selected = state.showUserApps,
                        onClick = { state.updateShowUserApps(!state.showUserApps) },
                    ),
                )
            )
            OverlayIconDropdownMenu(
                entry = filterEntry,
                collapseOnSelection = false,
            ) {
                Symbol(
                    symbol = MiuixIcons.Symbol.MoreCircle,
                    contentDescription = stringResource(R.string.scope_menu_type_filter),
                    tint = colorScheme.onBackground,
                )
            }
        },
    ) { contentPadding, topBarHeight ->
        PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = { refreshApps() },
            pullToRefreshState = pullState,
            contentPadding = PaddingValues(top = topBarHeight),
            modifier = Modifier.fillMaxHeight(),
        ) {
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
                Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.scope_global_title),
                        summary = if (scopeGlobal) stringResource(R.string.scope_global_on_summary) else null,
                        checked = scopeGlobal,
                        enabled = canToggleGlobal,
                        onCheckedChange = { state.setScopeGlobal(it) },
                    )
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.service_switch_title),
                        summary = switchSummary,
                        startAction = {
                            Symbol(
                                symbol = MiuixIcons.Symbol.Tune,
                                modifier = Modifier.padding(end = 6.dp),
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        },
                        checked = ready,
                        enabled = canToggle,
                        onCheckedChange = { state.setServiceEnabled(it) },
                    )
                }
            }

            item {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = stringResource(R.string.scope_search_hint),
                    singleLine = true,
                    leadingIcon = {
                        Symbol(
                            symbol = MiuixIcons.Symbol.Search,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariantSummary,
                            // 左侧留出与卡片内文字一致的视觉边距，避免放大镜贴近输入框边缘
                            modifier = Modifier.padding(start = 14.dp, end = 10.dp),
                        )
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Symbol(
                                    symbol = MiuixIcons.Symbol.Clear,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    } else null,
                )
            }

            if (apps == null) {
                item {
                    Text(
                        text = stringResource(R.string.scope_loading),
                        fontSize = 14.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 20.dp, start = 16.dp),
                    )
                }
            } else if (filtered.isEmpty()) {
                item {
                    Text(
                        text = stringResource(
                            if (!showSystem && !showUser) R.string.scope_no_type_selected
                            else R.string.scope_empty
                        ),
                        fontSize = 14.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 20.dp, start = 16.dp),
                    )
                }
            } else {
                items(filtered, key = { it.pkg }) { app ->
                    val entry = scope.entry(app.pkg)
                    val stateText = when {
                        entry.enabled -> stringResource(R.string.scope_state_enabled)
                        entry.fallback == ScopeConfig.FALLBACK_STOCK -> stringResource(R.string.scope_state_stock)
                        else -> stringResource(R.string.scope_state_casual)
                    }
                    // 图标按需异步解码，切换应用或列表滚动时复用 LRU 缓存
                    val icon by produceState<ImageBitmap?>(
                        initialValue = AppListLoader.getCachedIcon(app.pkg),
                        key1 = app.pkg,
                        key2 = app.lastUpdateTime,
                    ) {
                        if (value == null) {
                            value = withContext(Dispatchers.IO) {
                                AppListLoader.loadIcon(activity.packageManager, app.pkg)
                            }
                        }
                    }
                    val iconShape = RoundedCornerShape(11.dp)
                    Card(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth()
                            .then(if (scopeGlobal) Modifier.alpha(0.45f) else Modifier),
                    ) {
                        BasicComponent(
                            enabled = !scopeGlobal,
                            startAction = {
                                val bmp = icon
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = null,
                                        modifier = Modifier.size(44.dp).clip(iconShape),
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(iconShape)
                                            .background(colorScheme.surfaceVariant),
                                    )
                                }
                            },
                            endActions = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stateText,
                                        fontSize = 13.sp,
                                        fontWeight = if (entry.enabled) FontWeight.Medium else FontWeight.Normal,
                                        color = if (entry.enabled) colorScheme.primary else colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Symbol(
                                        symbol = MiuixIcons.Symbol.ChevronForward,
                                        contentDescription = stringResource(R.string.scope_open_app),
                                        tint = colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            },
                            onClick = if (scopeGlobal) null else ({ onOpenApp(app) }),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = app.label,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (app.pkg == ScopeConfig.RECOMMENDED_PACKAGE) RecommendedTag()
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = app.pkg,
                                fontSize = 12.sp,
                                color = colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = stringResource(R.string.scope_pull_refresh_hint),
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }
        }
    }

    // 批量调整确认弹窗：原厂 HAL 会触发 touchfeature-service 重启，必须二次确认
    val isStock = bulkTarget == ScopeConfig.FALLBACK_STOCK
    ConfirmDialog(
        show = showBulkDialog,
        title = stringResource(R.string.scope_bulk_confirm_title),
        message = stringResource(
            if (isStock) R.string.scope_bulk_stock_message
            else R.string.scope_bulk_casual_message
        ),
        confirmText = stringResource(
            if (isStock) R.string.scope_bulk_stock_confirm
            else R.string.scope_bulk_casual_confirm
        ),
        dismissText = stringResource(R.string.stock_confirm_cancel),
        onDismiss = { showBulkDialog = false },
        onConfirm = {
            showBulkDialog = false
            val pkgs = apps.orEmpty().map { it.pkg }
            val count = state.setAllNonScopeFallback(pkgs, bulkTarget)
            val msgRes = when {
                count == 0 -> R.string.scope_bulk_none
                isStock -> R.string.scope_bulk_stock_done
                else -> R.string.scope_bulk_casual_done
            }
            val msg = if (count == 0) activity.getString(msgRes) else activity.getString(msgRes, count)
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        },
    )
}
