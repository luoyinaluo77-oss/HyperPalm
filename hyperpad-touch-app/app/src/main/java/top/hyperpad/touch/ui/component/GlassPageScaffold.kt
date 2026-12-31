package top.hyperpad.touch.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 超大屏兜底内容区最大宽度（避免外接 4K 等屏幕无限拉宽）。 */
val PageContentMaxWidth = 1200.dp

/** 分组标题（SmallTitle）统一边距。 */
val SectionTitleMargin = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)

// GlassTopAppBar 内部默认左右留白 12dp，补齐差值使标题与操作按钮对齐下方卡片。
private val TopBarInternalPadding = 12.dp
private const val TopBarBlurRadius = 32f
private val TopBarBlurOverhang = 16.dp

/** 根据容器实际宽高计算自适应水平边距（手机/小窗、竖屏、横屏）。 */
private fun adaptiveHorizontalPadding(maxWidth: Dp, maxHeight: Dp): Dp = when {
    maxWidth < 480.dp -> 16.dp
    maxWidth < maxHeight -> (maxWidth * 0.048f).coerceIn(20.dp, 44.dp)
    else -> (maxWidth * 0.055f).coerceIn(36.dp, 96.dp)
}

/**
 * 为单页顶栏构建独立的内容层模糊采样源（不采样顶栏自身，防止自引用鬼影）。
 * 不传 `onDrawUnderlay`，由内层 `.background(surfaceColor)` 铺底，保持 `LayerBackdropNode` 单 pass 离屏录制。
 */
@Composable
fun rememberPageBlurBackdrop(): LayerBackdrop? {
    if (!isRuntimeShaderSupported()) return null
    return rememberLayerBackdrop()
}

/**
 * 全宽顶部渐进模糊带：将背景模糊与 `GlassTopAppBar` 前景解耦，
 * 使宽屏下前景标题/按钮可按 [PageContentMaxWidth] 居中对齐卡片，而模糊带仍铺满全宽。
 */
@Composable
private fun FullWidthTopBlurBand(
    backdrop: Backdrop?,
    height: Dp,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible || height <= 0.dp) return
    val surfaceColor = MiuixTheme.colorScheme.surface
    val scrimBrush = remember(surfaceColor) {
        Brush.verticalGradient(
            0f to surfaceColor.copy(alpha = 0.56f),
            0.25f to surfaceColor.copy(alpha = 0.48f),
            0.5f to surfaceColor.copy(alpha = 0.34f),
            0.75f to surfaceColor.copy(alpha = 0.16f),
            0.90f to surfaceColor.copy(alpha = 0.05f),
            1f to Color.Transparent,
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height + TopBarBlurOverhang)
            .graphicsLayer { alpha = 1f }
            .then(
                if (backdrop != null) {
                    Modifier.progressiveTextureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        blurRadius = TopBarBlurRadius,
                        gradient = ProgressiveBlur.Top,
                        enabled = true,
                    )
                } else {
                    Modifier
                },
            )
            .drawWithContent {
                drawContent()
                drawRect(brush = scrimBrush)
            },
    )
}

/**
 * 基于 [LazyListState] 的透明模糊顶栏页面容器：
 *   - 顶栏使用 Miuix 原生 [GlassTopAppBar]，配合全宽 [FullWidthTopBlurBand]；
 *   - 不挂 `scrollBehavior.nestedScrollConnection`（避免 ExitUntilCollapsed 临界点拦截手势），
 *     改由列表实际滚动偏移 1:1 驱动 `appBarState.heightOffset`；
 *   - 外层保留 [Scaffold] 以提供 Miuix 弹层宿主（OverlayDropdownPopup / ConfirmDialog 等）。
 */
@Composable
fun GlassLazyPageScaffold(
    title: String,
    listState: LazyListState,
    includeNavBarBottomInset: Boolean = false,
    largeTitleFontWeight: FontWeight? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (contentPadding: PaddingValues, topBarHeight: Dp) -> Unit,
) {
    val appBarState = rememberTopAppBarState()
    val scrollBehavior = MiuixScrollBehavior(appBarState)
    val blurBackdrop = rememberPageBlurBackdrop()
    val surfaceColor = MiuixTheme.colorScheme.surface
    val density = LocalDensity.current

    var barHeightPx by remember { mutableIntStateOf(0) }
    var currentBarHeightPx by remember { mutableIntStateOf(0) }
    val barHeight = with(density) { barHeightPx.toDp() }
    val currentBarHeight = with(density) { currentBarHeightPx.toDp() }

    // 缓存前几项实测高度，用于将 LazyListState 滚动量连续换算为像素偏移，避免首项较矮时跳变
    val itemHeights = remember { HashMap<Int, Int>() }
    LaunchedEffect(listState, appBarState) {
        snapshotFlow {
            val info = listState.layoutInfo
            for (item in info.visibleItemsInfo) {
                if (item.index < 6) {
                    itemHeights[item.index] = item.size
                }
            }
            val firstIdx = listState.firstVisibleItemIndex
            val firstOff = listState.firstVisibleItemScrollOffset
            if (firstIdx == 0) {
                firstOff.toFloat()
            } else if (firstIdx >= 6) {
                Float.MAX_VALUE
            } else {
                var sum = firstOff
                for (i in 0 until firstIdx) {
                    sum += itemHeights[i] ?: 0
                }
                sum.toFloat()
            }
        }.collect { scrolledPx ->
            appBarState.heightOffset = if (scrolledPx == Float.MAX_VALUE) {
                appBarState.heightOffsetLimit
            } else {
                -scrolledPx
            }
        }
    }

    val isContentScrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }

    val navBottom = if (includeNavBarBottomInset) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }

    Scaffold(
        contentWindowInsets = WindowInsets.systemBars
            .add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        val safePadding = rememberBottomSafeContentPadding(
            PaddingValues(
                top = barHeight,
                bottom = innerPadding.calculateBottomPadding() + navBottom,
            ),
        )
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val sidePadding = adaptiveHorizontalPadding(maxWidth, maxHeight)
            val topBarSideOffset = (sidePadding - TopBarInternalPadding).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (blurBackdrop != null) Modifier.layerBackdrop(blurBackdrop) else Modifier)
                    .background(surfaceColor),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = PageContentMaxWidth)
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .padding(horizontal = sidePadding),
                ) {
                    content(safePadding, barHeight)
                }
            }
            FullWidthTopBlurBand(
                backdrop = blurBackdrop,
                height = currentBarHeight,
                visible = isContentScrolled,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            GlassTopAppBar(
                title = title,
                isContentScrolled = isContentScrolled,
                // Miuix TopAppBarLayout 对 largeTitle 硬编码了 FontWeight.Normal，
                // 需要自定义展开态字重时用空格占位保持高度与折叠动画一致，再于前景叠绘同位置标题。
                largeTitle = if (largeTitleFontWeight != null) " " else title,
                backdrop = blurBackdrop,
                scrollBehavior = scrollBehavior,
                progressiveBlur = false,
                backgroundAlpha = { 0f },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = PageContentMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = topBarSideOffset),
                contentModifier = Modifier.onSizeChanged { size ->
                    currentBarHeightPx = size.height
                    if (size.height > barHeightPx) barHeightPx = size.height
                },
                navigationIcon = navigationIcon,
                actions = actions,
            )
            if (largeTitleFontWeight != null && currentBarHeight > 0.dp) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = PageContentMaxWidth)
                        .fillMaxWidth()
                        .height(currentBarHeight)
                        .padding(start = sidePadding, end = sidePadding, bottom = 12.dp)
                        .graphicsLayer {
                            alpha = (1f - appBarState.collapsedFraction * 1.4f).coerceIn(0f, 1f)
                        },
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(
                        text = title,
                        fontSize = MiuixTheme.textStyles.title1.fontSize,
                        fontWeight = largeTitleFontWeight,
                        color = MiuixTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 基于 [ScrollState] 的透明模糊顶栏页面容器（适用于固定卡片的二级页）。
 */
@Composable
fun GlassScrollPageScaffold(
    title: String,
    scrollState: ScrollState,
    includeNavBarBottomInset: Boolean = true,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (contentPadding: PaddingValues) -> Unit,
) {
    val appBarState = rememberTopAppBarState()
    val scrollBehavior = MiuixScrollBehavior(appBarState)
    val blurBackdrop = rememberPageBlurBackdrop()
    val surfaceColor = MiuixTheme.colorScheme.surface
    val density = LocalDensity.current

    var barHeightPx by remember { mutableIntStateOf(0) }
    var currentBarHeightPx by remember { mutableIntStateOf(0) }
    val barHeight = with(density) { barHeightPx.toDp() }
    val currentBarHeight = with(density) { currentBarHeightPx.toDp() }

    LaunchedEffect(scrollState, appBarState) {
        snapshotFlow { scrollState.value }
            .collect { value -> appBarState.heightOffset = -value.toFloat() }
    }

    val isContentScrolled by remember(scrollState) {
        derivedStateOf { scrollState.value > 0 }
    }

    val navBottom = if (includeNavBarBottomInset) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }

    Scaffold(
        contentWindowInsets = WindowInsets.systemBars
            .add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        val safePadding = rememberBottomSafeContentPadding(
            PaddingValues(
                top = barHeight,
                bottom = innerPadding.calculateBottomPadding() + navBottom,
            ),
        )
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val sidePadding = adaptiveHorizontalPadding(maxWidth, maxHeight)
            val topBarSideOffset = (sidePadding - TopBarInternalPadding).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (blurBackdrop != null) Modifier.layerBackdrop(blurBackdrop) else Modifier)
                    .background(surfaceColor),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = PageContentMaxWidth)
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .padding(horizontal = sidePadding),
                ) {
                    content(safePadding)
                }
            }
            FullWidthTopBlurBand(
                backdrop = blurBackdrop,
                height = currentBarHeight,
                visible = isContentScrolled,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            GlassTopAppBar(
                title = title,
                isContentScrolled = isContentScrolled,
                largeTitle = title,
                backdrop = blurBackdrop,
                scrollBehavior = scrollBehavior,
                progressiveBlur = false,
                backgroundAlpha = { 0f },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = PageContentMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = topBarSideOffset),
                contentModifier = Modifier.onSizeChanged { size ->
                    currentBarHeightPx = size.height
                    if (size.height > barHeightPx) barHeightPx = size.height
                },
                navigationIcon = navigationIcon,
                actions = actions,
            )
        }
    }
}
