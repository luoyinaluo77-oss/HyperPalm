package top.hyperpad.touch.ui.screen

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import top.hyperpad.touch.R
import top.hyperpad.touch.data.AppPrefs
import top.hyperpad.touch.data.ProbeResult
import top.hyperpad.touch.data.ScopeConfig
import top.hyperpad.touch.data.ScopeEntry
import top.hyperpad.touch.data.ScopeStore
import top.hyperpad.touch.data.SystemProbe
import top.hyperpad.touch.ui.theme.ColorMode

enum class NavStyle(val value: Int) {
    STANDARD(0), FLOATING(2);

    companion object {
        /** 兼容旧版持久化值：仅 2 映射为 FLOATING，其余归为 STANDARD。 */
        fun fromValue(value: Int): NavStyle = if (value == FLOATING.value) FLOATING else STANDARD
    }
}

class MainUiState(private val activity: Activity) {

    private val prefs = activity.getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE)
    private val scopeWriter = Executors.newSingleThreadExecutor()

    /** 0 跟随系统 / 1 日间 / 2 夜间 */
    var themeMode by mutableStateOf(prefs.getInt(KEY_THEME_MODE, 0))
        private set

    var navStyle by mutableStateOf(NavStyle.fromValue(prefs.getInt(KEY_NAV_STYLE, NavStyle.FLOATING.value)))
        private set

    /** 当前仅支持 0（规则过滤）；存量旧值读取时归零。 */
    var filterMode by mutableStateOf(0)
        private set

    init {
        if (prefs.getInt(KEY_FILTER_MODE, 0) != 0) {
            prefs.edit().putInt(KEY_FILTER_MODE, 0).apply()
        }
    }

    var scopeConfig by mutableStateOf(ScopeConfig.default())
        private set

    var showSystemApps by mutableStateOf(prefs.getBoolean(KEY_SCOPE_SHOW_SYSTEM, false))
        private set

    var showUserApps by mutableStateOf(prefs.getBoolean(KEY_SCOPE_SHOW_USER, true))
        private set

    var scopeSaving by mutableStateOf(false)
        private set

    @Volatile
    private var scopeLoading = false

    val colorMode: ColorMode
        get() = when (themeMode) {
            1 -> ColorMode.LIGHT
            2 -> ColorMode.DARK
            else -> ColorMode.SYSTEM
        }

    var checking by mutableStateOf(false)
        private set

    var probe by mutableStateOf<ProbeResult?>(null)
        private set

    var toggling by mutableStateOf(false)
        private set

    var togglingLockDis by mutableStateOf(false)
        private set

    var restarting by mutableStateOf(false)
        private set

    /** Activity 是否处于前台（RESUMED），由 MainActivity 生命周期回调更新。 */
    var isResumed by mutableStateOf(false)
        private set

    fun setForeground(foreground: Boolean) {
        isResumed = foreground
    }

    fun updateThemeMode(index: Int) {
        if (index !in 0..2) return
        themeMode = index
        prefs.edit().putInt(KEY_THEME_MODE, index).apply()
    }

    fun updateFilterMode(index: Int) {
        if (index != 0) return
        filterMode = 0
        prefs.edit().putInt(KEY_FILTER_MODE, 0).apply()
    }

    fun updateNavStyle(style: NavStyle) {
        navStyle = style
        // 持久化自定义数值（保持 2 = FLOATING 与旧数据兼容，见 NavStyle.fromValue）
        prefs.edit().putInt(KEY_NAV_STYLE, style.value).apply()
    }

    fun refresh() {
        if (checking) return
        checking = true
        Thread {
            val result = try {
                SystemProbe.probe(activity)
            } catch (_: Throwable) {
                null
            }
            activity.runOnUiThread {
                if (result != null) probe = result
                checking = false
            }
        }.start()
    }

    /** 从模块读取 scope.conf（进入作用域页/详情页时调用）；保存中或已在读取时不重复发起 su。 */
    fun refreshScope() {
        if (scopeLoading || scopeSaving) return
        scopeLoading = true
        Thread {
            val cfg = try {
                ScopeStore.read()
            } catch (_: Throwable) {
                null
            }
            activity.runOnUiThread {
                scopeLoading = false
                if (cfg != null && !scopeSaving) scopeConfig = cfg
            }
        }.start()
    }

    /** 本地立即生效 + 后台串行写回 scope.conf（monitor 会在 0.6 秒内感知）。 */
    private fun updateScope(transform: (ScopeConfig) -> ScopeConfig) {
        val next = transform(scopeConfig)
        if (next == scopeConfig) return
        scopeConfig = next
        scopeSaving = true
        scopeWriter.execute {
            val ok = try {
                ScopeStore.write(next)
            } catch (_: Throwable) {
                false
            }
            activity.runOnUiThread {
                scopeSaving = false
                if (!ok) {
                    Toast.makeText(activity, R.string.toast_scope_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun setScopeGlobal(enabled: Boolean) {
        updateScope { it.copy(global = enabled) }
    }

    /** 更新“显示系统应用”筛选并持久化；仅影响列表展示，不改变作用域配置。 */
    fun updateShowSystemApps(show: Boolean) {
        showSystemApps = show
        prefs.edit().putBoolean(KEY_SCOPE_SHOW_SYSTEM, show).apply()
    }

    /** 更新“显示用户应用”筛选并持久化；仅影响列表展示，不改变作用域配置。 */
    fun updateShowUserApps(show: Boolean) {
        showUserApps = show
        prefs.edit().putBoolean(KEY_SCOPE_SHOW_USER, show).apply()
    }

    /** 批量设置全部非作用域应用的 fallback（跳过 enabled=true），返回实际变更数。 */
    fun setAllNonScopeFallback(packages: List<String>, fallback: String): Int {
        val fb = if (fallback == ScopeConfig.FALLBACK_STOCK) ScopeConfig.FALLBACK_STOCK else ScopeConfig.FALLBACK_CASUAL
        val nextEntries = scopeConfig.entries.toMutableMap()
        var changed = 0
        for (pkg in packages) {
            val cur = nextEntries[pkg] ?: ScopeEntry(enabled = false, fallback = ScopeConfig.FALLBACK_CASUAL)
            if (cur.enabled) continue
            nextEntries[pkg] = ScopeEntry(enabled = false, fallback = fb)
            changed++
        }
        if (changed > 0) {
            updateScope { it.copy(entries = nextEntries) }
        }
        return changed
    }

    fun setAppScopeEnabled(pkg: String, enabled: Boolean) {
        updateScope { cfg ->
            val cur = cfg.entry(pkg)
            cfg.withEntry(pkg, cur.copy(enabled = enabled))
        }
    }

    fun setAppFallback(pkg: String, fallback: String) {
        val fb = if (fallback == ScopeConfig.FALLBACK_STOCK) ScopeConfig.FALLBACK_STOCK else ScopeConfig.FALLBACK_CASUAL
        updateScope { cfg ->
            val cur = cfg.entry(pkg)
            cfg.withEntry(pkg, ScopeEntry(cur.enabled, fb))
        }
    }

    /** 快捷开关：调用模块 ctl.sh 启停服务，完成后刷新状态。 */
    fun setServiceEnabled(enable: Boolean) {
        if (toggling || restarting || togglingLockDis) return
        toggling = true
        Thread {
            val ok = try {
                SystemProbe.controlService(enable)
            } catch (_: Throwable) {
                false
            }
            activity.runOnUiThread {
                toggling = false
                val msg = when {
                    !ok -> R.string.toast_service_failed
                    enable -> R.string.toast_service_enabled
                    else -> R.string.toast_service_disabled
                }
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                refresh()
                refreshScope()
            }
        }.start()
    }

    /** 切换笔尖灵敏度增强（低起笔锁距），完成后刷新状态并提示结果。 */
    fun setLowLockDis(enabled: Boolean) {
        if (togglingLockDis || toggling || restarting) return
        togglingLockDis = true
        Thread {
            val ok = try {
                SystemProbe.setLowLockDis(enabled)
            } catch (_: Throwable) {
                false
            }
            activity.runOnUiThread {
                togglingLockDis = false
                val msg = when {
                    !ok -> R.string.toast_lockdis_failed
                    enabled -> R.string.toast_lockdis_enabled
                    else -> R.string.toast_lockdis_disabled
                }
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                refresh()
            }
        }.start()
    }

    /** 重启服务：mode = all / palmd / hal；完成后刷新状态并回调关闭菜单。 */
    fun restartService(mode: String, onFinished: () -> Unit = {}) {
        if (restarting || toggling || togglingLockDis) return
        restarting = true
        Thread {
            val ok = try {
                SystemProbe.restartService(mode)
            } catch (_: Throwable) {
                false
            }
            activity.runOnUiThread {
                restarting = false
                val msg = when {
                    !ok -> R.string.toast_restart_failed
                    mode == "palmd" -> R.string.toast_restart_palmd
                    mode == "hal" -> R.string.toast_restart_hal
                    else -> R.string.toast_restart_all
                }
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                onFinished()
                refresh()
            }
        }.start()
    }

    companion object {
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_NAV_STYLE = "nav_style"
        private const val KEY_FILTER_MODE = "filter_mode"
        private const val KEY_SCOPE_SHOW_SYSTEM = "scope_show_system"
        private const val KEY_SCOPE_SHOW_USER = "scope_show_user"
    }
}
