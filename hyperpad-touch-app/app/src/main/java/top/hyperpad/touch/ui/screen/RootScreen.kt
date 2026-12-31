package top.hyperpad.touch.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.hyperpad.touch.data.InstalledApp
import top.hyperpad.touch.ui.component.TopLevelShell
import top.hyperpad.touch.ui.component.TopTab
import top.yukonga.miuix.kmp.nav.core.NavController
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.navBackStackOf

/** 导航路由键：顶层 3 页签由 HorizontalPager 驱动，二级页经 miuix-nav 入栈覆盖。 */
sealed interface Route : NavKey {
    data object Shell : Route
    data class AppDetail(val app: InstalledApp) : Route
    data object Dev : Route
    data object Disclaimer : Route
    data object ThirdPartyLicenses : Route
}

@Composable
fun HyperPadRoot(
    activity: ComponentActivity,
    state: MainUiState,
    onPreviewNotices: () -> Unit,
) {
    val backStack = remember { navBackStackOf(Route.Shell) }
    val controller = remember(backStack) { NavController(backStack) }

    // 前台每 5s 刷新状态，退到后台停止轮询
    LaunchedEffect(state.isResumed) {
        if (state.isResumed) {
            state.refresh()
            state.refreshScope()
            while (true) {
                delay(5000L)
                state.refresh()
            }
        }
    }

    NavDisplay(
        backStack = backStack,
        onBack = { controller.pop() },
        effects = NavDisplayEffects.None,
    ) {
        entry<Route.Shell> {
            MainShell(
                activity = activity,
                state = state,
                onOpenApp = { app ->
                    // 防止重复入栈导致 NavDisplay contentKey 冲突
                    val current = backStack.lastOrNull()
                    if (current !is Route.AppDetail || current.app.pkg != app.pkg) {
                        controller.push(Route.AppDetail(app))
                    }
                },
                onOpenDev = { controller.push(Route.Dev) },
                onOpenDisclaimer = { controller.push(Route.Disclaimer) },
                onOpenThirdPartyLicenses = { controller.push(Route.ThirdPartyLicenses) },
            )
        }
        entry<Route.AppDetail>(contentKey = { it.app.pkg }) { route ->
            AppDetailScreen(
                activity = activity,
                state = state,
                app = route.app,
                onBack = { controller.pop() },
            )
        }
        entry<Route.Dev> {
            DevScreen(
                activity = activity,
                state = state,
                onBack = { controller.pop() },
                onPreviewNotices = onPreviewNotices,
            )
        }
        entry<Route.Disclaimer> {
            DisclaimerScreen(
                activity = activity,
                onBack = { controller.pop() },
            )
        }
        entry<Route.ThirdPartyLicenses> {
            ThirdPartyLicensesScreen(
                activity = activity,
                onBack = { controller.pop() },
            )
        }
    }
}

/** 与 Miuix PagerNavigationSpringSpec 一致的阻尼曲线。 */
private val PagerNavSpringSpec = spring<Float>(
    dampingRatio = 0.90f,
    stiffness = 322.2f,
)

@Composable
private fun MainShell(
    activity: ComponentActivity,
    state: MainUiState,
    onOpenApp: (InstalledApp) -> Unit,
    onOpenDev: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onOpenThirdPartyLicenses: () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = TopTab.Home.ordinal,
        pageCount = { TopTab.entries.size },
    )
    val scope = rememberCoroutineScope()
    var selectedPage by remember { mutableIntStateOf(TopTab.Home.ordinal) }
    val navJobHolder = remember { arrayOfNulls<Job>(1) }

    // 手势滑页时同步底栏选中下标；程序切页期间由点击目标锁定，避免指示器回弹抖动
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.targetPage }
            .collect { target ->
                if (navJobHolder[0]?.isActive != true) {
                    selectedPage = target
                }
            }
    }

    val selectTab: (TopTab) -> Unit = remember(pagerState, scope) {
        { tab ->
            val target = tab.ordinal
            if (selectedPage != target || pagerState.currentPage != target) {
                selectedPage = target
                navJobHolder[0]?.cancel()
                navJobHolder[0] = scope.launch {
                    pagerState.animateScrollToPage(
                        page = target,
                        animationSpec = PagerNavSpringSpec,
                    )
                }
            }
        }
    }
    val selectedIndexProvider = remember { { selectedPage } }

    TopLevelShell(
        navStyle = state.navStyle,
        selectedIndexProvider = selectedIndexProvider,
        onSelect = selectTab,
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            // 仅 3 个顶层页签，全部保活免重建，避免翻页时现场组合页面造成掉帧
            beyondViewportPageCount = TopTab.entries.size - 1,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                snapAnimationSpec = PagerNavSpringSpec,
            ),
            key = { TopTab.entries[it].name },
        ) { page ->
            when (TopTab.entries[page]) {
                TopTab.Home -> MainScreen(
                    activity = activity,
                    state = state,
                )
                TopTab.Scope -> ScopeListScreen(
                    activity = activity,
                    state = state,
                    onOpenApp = onOpenApp,
                )
                TopTab.About -> AboutScreen(
                    activity = activity,
                    state = state,
                    onOpenDev = onOpenDev,
                    onOpenDisclaimer = onOpenDisclaimer,
                    onOpenThirdPartyLicenses = onOpenThirdPartyLicenses,
                )
            }
        }
    }
}
