package top.hyperpad.touch.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.hyperpad.touch.R
import top.hyperpad.touch.ui.screen.NavStyle
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDisplayMode
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.HomeButton
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 顶层导航页签：主页 / 作用域 / 关于（顺序即 HorizontalPager 的页面下标）。 */
enum class TopTab(val labelRes: Int) {
    Home(R.string.tab_home),
    Scope(R.string.tab_scope),
    About(R.string.tab_about),
}

/** 当前页签对应的矢量图标（由 Miuix Symbol 转换）。 */
@Composable
private fun rememberTabIcons(): Map<TopTab, ImageVector> = remember {
    mapOf(
        TopTab.Home to MiuixIcons.Symbol.HomeButton.toImageVector(),
        TopTab.Scope to MiuixIcons.Symbol.AppSettings.toImageVector(),
        TopTab.About to MiuixIcons.Symbol.Info.toImageVector(),
    )
}

private val FloatingBarSideMargin = 24.dp
private val FloatingBarMaxWidth = 640.dp

/** 滚动内容末尾的额外呼吸留白。 */
val BottomContentBreath = 16.dp

/**
 * 滚动页面的底部安全留白（Dp）：由 [TopLevelShell] 依据当前底栏样式与系统导航栏高度下发。
 *   - 悬浮底栏：原生 GlassNavigationBar 高度 + 悬浮底边距 + 系统导航栏高度 + 呼吸留白；
 *   - 标准底栏：仅呼吸留白（底栏本身占据布局空间，已由 Scaffold innerPadding 让位）；
 *   - 未被外壳包裹的二级页：使用默认值（呼吸留白）。
 */
val LocalBottomContentPadding = staticCompositionLocalOf { BottomContentBreath }

/**
 * 将页面 Scaffold 的 [innerPadding] 与全局底部安全留白合并为滚动列表的 contentPadding：
 * top/start/end 保持原有让位，底部追加统一留白，保证最后一行刚好滚到底栏上方，
 * 同时页面内容仍可滚动穿过悬浮底栏后方以提供玻璃采样。
 */
@Composable
fun rememberBottomSafeContentPadding(innerPadding: PaddingValues): PaddingValues {
    val extra = LocalBottomContentPadding.current
    val layoutDirection = LocalLayoutDirection.current
    return remember(innerPadding, extra, layoutDirection) {
        PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
            bottom = innerPadding.calculateBottomPadding() + extra,
        )
    }
}

/**
 * 顶层页面外壳：3 个页签由调用方持有的 [PagerState] 统一驱动，底栏只读页签下标、不做路由入栈。
 *
 *   - 悬浮样式（FLOATING）：采用 Miuix 原生 [GlassNavigationBar]，放在 Scaffold 内部、`layerBackdrop`
 *     之外（避免玻璃自采样，并随页面弹层遮罩一同变暗）；由内层 `.background(surfaceColor)` 铺底，
 *     不传 `onDrawUnderlay` 以保持 `LayerBackdropNode` 单 pass 离屏录制。
 *   - 标准样式（STANDARD）：Miuix [NavigationBar]，内容按底栏高度让位。
 *   - 读取选中下标下沉到独立底栏子组件，避免翻页时触发内容层整树重组。
 */
@Composable
fun TopLevelShell(
    navStyle: NavStyle,
    selectedIndexProvider: () -> Int,
    onSelect: (TopTab) -> Unit,
    content: @Composable () -> Unit,
) {
    val floating = navStyle == NavStyle.FLOATING
    val icons = rememberTabIcons()
    val scheme = MiuixTheme.colorScheme
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    if (floating) {
        val shaderSupported = remember { isRuntimeShaderSupported() }
        val surfaceColor = scheme.surface
        val backdrop = if (shaderSupported) rememberLayerBackdrop() else null
        val bottomClearance = GlassNavigationBarDefaults.Height + 16.dp + BottomContentBreath + navBarBottom
        val labels = TopTab.entries.map { stringResource(it.labelRes) }
        val glassItems = remember(labels, icons) {
            TopTab.entries.mapIndexed { idx, tab ->
                GlassNavigationItem(
                    label = labels[idx],
                    icon = icons.getValue(tab),
                )
            }
        }

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                        .background(surfaceColor),
                ) {
                    CompositionLocalProvider(LocalBottomContentPadding provides bottomClearance) {
                        content()
                    }
                }
                FloatingGlassBarSlot(
                    selectedIndexProvider = selectedIndexProvider,
                    items = glassItems,
                    backdrop = backdrop,
                    onSelect = onSelect,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = FloatingBarMaxWidth)
                        .padding(horizontal = FloatingBarSideMargin),
                )
            }
        }
    } else {
        Scaffold(
            bottomBar = {
                StandardBottomBarSlot(
                    selectedIndexProvider = selectedIndexProvider,
                    icons = icons,
                    onSelect = onSelect,
                )
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { innerPadding ->
            CompositionLocalProvider(LocalBottomContentPadding provides BottomContentBreath) {
                Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    content()
                }
            }
        }
    }
}

/** 独立读取选中下标，仅重绘悬浮底栏自身，不连带重组外层内容与 backdrop。 */
@Composable
private fun FloatingGlassBarSlot(
    selectedIndexProvider: () -> Int,
    items: List<GlassNavigationItem>,
    backdrop: Backdrop?,
    onSelect: (TopTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = selectedIndexProvider().coerceIn(0, TopTab.entries.lastIndex)
    GlassNavigationBar(
        items = items,
        selectedIndex = selectedIndex,
        onSelect = { idx ->
            TopTab.entries.getOrNull(idx)?.let(onSelect)
        },
        backdrop = backdrop,
        modifier = modifier,
    )
}

/** 独立读取选中下标，仅重绘标准底栏自身。 */
@Composable
private fun StandardBottomBarSlot(
    selectedIndexProvider: () -> Int,
    icons: Map<TopTab, ImageVector>,
    onSelect: (TopTab) -> Unit,
) {
    val currentTab = TopTab.entries[selectedIndexProvider().coerceIn(0, TopTab.entries.lastIndex)]
    NavigationBar(mode = NavigationBarDisplayMode.IconAndText) {
        TopTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == currentTab,
                onClick = { onSelect(tab) },
                icon = icons.getValue(tab),
                label = stringResource(tab.labelRes),
            )
        }
    }
}
