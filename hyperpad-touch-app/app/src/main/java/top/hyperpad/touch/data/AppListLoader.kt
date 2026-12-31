package top.hyperpad.touch.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

data class InstalledApp(
    val pkg: String,
    val label: String,
    val isSystem: Boolean,
    val lastUpdateTime: Long = 0L,
)

/**
 * 枚举已安装应用（依赖 QUERY_ALL_PACKAGES）：
 * - 元数据缓存在内存与 `cacheDir/app_list_cache_v1.json`，按 `lastUpdateTime` 增量更新名称；
 * - 图标按需懒加载，缓存在独立 LRU 中（匹配高分屏 44dp 显示尺寸）。
 */
object AppListLoader {

    private const val ICON_PX = 128
    private const val ICON_CACHE_SIZE = 160
    private const val CACHE_FILE_NAME = "app_list_cache_v1.json"

    @Volatile
    private var cachedList: List<InstalledApp>? = null

    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_SIZE)

    fun cached(): List<InstalledApp>? = cachedList

    /** 优先返回内存缓存，否则尝试从磁盘缓存恢复，避免冷启动阻塞等待扫包。 */
    fun loadCached(context: Context): List<InstalledApp>? {
        cachedList?.let { return it }
        val fromDisk = readDiskCache(context) ?: return null
        cachedList = fromDisk
        return fromDisk
    }

    fun getCachedIcon(pkg: String): ImageBitmap? = synchronized(iconCache) {
        iconCache.get(pkg)
    }

    /** 按需加载并解码单个应用图标；调用方应置于后台线程。 */
    fun loadIcon(pm: PackageManager, pkg: String): ImageBitmap? {
        getCachedIcon(pkg)?.let { return it }
        val bmp = try {
            drawableToBitmap(pm.getApplicationIcon(pkg))
        } catch (_: Throwable) {
            return null
        }
        synchronized(iconCache) {
            iconCache.put(pkg, bmp)
        }
        return bmp
    }

    /**
     * 增量刷新已安装应用元数据：仅对新增或 `lastUpdateTime` 变更的包调用 `loadLabel`，
     * 并淘汰已更新包的旧图标缓存；`forceReloadLabels = true` 时强制全量重载名称与图标。
     */
    fun refresh(
        context: Context,
        pm: PackageManager,
        selfPkg: String,
        forceReloadLabels: Boolean = false,
    ): List<InstalledApp> {
        val prevList = cachedList ?: readDiskCache(context)
        val prevByPkg = prevList?.associateBy { it.pkg }.orEmpty()

        val packages = pm.getInstalledPackages(0)
        val list = ArrayList<InstalledApp>(packages.size)
        val seen = HashSet<String>(packages.size)

        for (pi in packages) {
            val ai = pi.applicationInfo ?: continue
            val pkg = pi.packageName
            if (pkg == selfPkg || !seen.add(pkg)) continue

            val updatedAt = pi.lastUpdateTime
            val prev = prevByPkg[pkg]
            val unchanged = !forceReloadLabels && prev != null && prev.lastUpdateTime == updatedAt

            val label = if (unchanged) {
                prev.label
            } else {
                synchronized(iconCache) { iconCache.remove(pkg) }
                try {
                    ai.loadLabel(pm).toString().ifBlank { pkg }
                } catch (_: Throwable) {
                    pkg
                }
            }
            val isSystem = (ai.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            list.add(InstalledApp(pkg, label, isSystem, updatedAt))
        }

        if (forceReloadLabels) {
            synchronized(iconCache) { iconCache.evictAll() }
        }

        // 推荐应用置顶，其余按应用名排序
        val sorted = list.sortedWith(
            compareBy<InstalledApp> { if (it.pkg == ScopeConfig.RECOMMENDED_PACKAGE) 0 else 1 }
                .thenBy { it.label.lowercase() }
        )
        cachedList = sorted
        writeDiskCache(context, sorted)
        return sorted
    }

    fun labelFor(pm: PackageManager, pkg: String): String = try {
        val ai = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(ai).toString()
    } catch (_: Throwable) {
        pkg
    }

    private fun readDiskCache(context: Context): List<InstalledApp>? = try {
        val file = File(context.cacheDir, CACHE_FILE_NAME)
        if (!file.isFile) return null
        val arr = JSONArray(file.readText(Charsets.UTF_8))
        val out = ArrayList<InstalledApp>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pkg = obj.optString("pkg")
            if (pkg.isEmpty()) continue
            out.add(
                InstalledApp(
                    pkg = pkg,
                    label = obj.optString("label").ifBlank { pkg },
                    isSystem = obj.optBoolean("isSystem", false),
                    lastUpdateTime = obj.optLong("lastUpdateTime", 0L),
                ),
            )
        }
        out.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }

    private fun writeDiskCache(context: Context, list: List<InstalledApp>) {
        try {
            val arr = JSONArray()
            for (app in list) {
                arr.put(
                    JSONObject()
                        .put("pkg", app.pkg)
                        .put("label", app.label)
                        .put("isSystem", app.isSystem)
                        .put("lastUpdateTime", app.lastUpdateTime),
                )
            }
            val target = File(context.cacheDir, CACHE_FILE_NAME)
            val tmp = File(context.cacheDir, "$CACHE_FILE_NAME.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun drawableToBitmap(d: Drawable): ImageBitmap {
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(canvas)
        return bmp.asImageBitmap()
    }
}
