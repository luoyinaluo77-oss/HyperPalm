package top.hyperpad.touch.data

import android.app.Activity
import android.os.Build
import java.util.concurrent.TimeUnit

data class DeviceInfo(
    val model: String,
    val osVersion: String,
    val kernel: String,
    val rootManager: String,
    val screen: String,
    val appVersion: String,
)

data class ProbeResult(
    val rootOk: Boolean,
    val moduleInstalled: Boolean,
    val moduleDisabled: Boolean,
    val moduleVersion: String?,
    val halPatched: Boolean,
    val palmdRunning: Boolean,
    val device: DeviceInfo,
    /** 原厂 HAL 库版本不在模块补丁配方白名单内（模块拒绝接管，保持原厂触控）。 */
    val halUnsupported: Boolean = false,
    /** 起笔锁距降低开关状态（由 `ctl.sh status` 的 `lockdis=1` 读取）。 */
    val lowLockDis: Boolean = false,
)

/**
 * 通过一次 su 调用探测 KSU 模块状态与设备信息。
 * 只用一条 su 命令（HyperOS 下同一 su 会话连续写操作不可靠，读也统一走一个进程）。
 */
object SystemProbe {

    const val MODULE_ID = "hyperpad_touch"
    const val PATCHED_MD5 = "c8bb87dadf90367c83f0d883562d736e"

    private val suPaths = arrayOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/data/adb/ksu/bin/su",
        "/debug_ramdisk/su",
        "/sbin/su",
    )

    private val script: String = """
        echo __BEGIN__
        echo "uid=§(id -u 2>/dev/null)"
        if [ -x /data/adb/ksu/bin/ksud ]; then
          echo "ksud=§(/data/adb/ksu/bin/ksud -V 2>/dev/null | head -1)"
        fi
        echo "market=§(getprop ro.product.marketname 2>/dev/null)"
        echo "miui_name=§(getprop ro.mi.os.version.name 2>/dev/null)"
        echo "miui_inc=§(getprop ro.mi.os.version.incremental 2>/dev/null)"
        if [ -d /data/adb/modules/$MODULE_ID ]; then echo "module=1"; else echo "module=0"; fi
        if [ -f /data/adb/modules/$MODULE_ID/disable ] || [ -f /data/adb/modules/$MODULE_ID/remove ]; then
          echo "module_disabled=1"
        else
          echo "module_disabled=0"
        fi
        if [ -f /data/adb/hyperpad_touch/disable ]; then echo "runtime_disabled=1"; else echo "runtime_disabled=0"; fi
        echo "module_version=§(grep '^version=' /data/adb/modules/$MODULE_ID/module.prop 2>/dev/null | head -1 | cut -d= -f2-)"
        echo "hal_md5=§(md5sum /odm/lib64/libtouchreport_alg.so 2>/dev/null | cut -d' ' -f1)"
        echo "hal_mounts=§(grep -c libtouchreport_alg /proc/self/mountinfo 2>/dev/null)"
        echo "palmd_pid=§(pidof palmd-arm64 2>/dev/null)"
        echo "lockdis=§(sh /data/adb/modules/$MODULE_ID/scripts/ctl.sh status 2>/dev/null | grep '^lockdis=' | head -1 | cut -d= -f2-)"
        if [ -f /data/adb/hyperpad_touch/hal_unsupported ]; then echo "hal_unsupported=1"; else echo "hal_unsupported=0"; fi
        echo "uname=§(uname -r 2>/dev/null)"
        echo __END__
    """.trimIndent().replace('§', '$')

    fun probe(activity: Activity): ProbeResult {
        val base = localDeviceInfo(activity)
        val output = execRoot(script)

        val map: Map<String, String> = output?.lineSequence()
            ?.mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1).trim()
            }
            ?.toMap()
            ?: emptyMap()

        val rootOk = output != null && map["uid"] == "0"
        if (!rootOk) {
            return ProbeResult(
                rootOk = false,
                moduleInstalled = false,
                moduleDisabled = false,
                moduleVersion = null,
                halPatched = false,
                palmdRunning = false,
                device = base.copy(rootManager = "未获取 Root"),
            )
        }

        val moduleInstalled = map["module"] == "1"
        val moduleDisabled = map["module_disabled"] == "1" || map["runtime_disabled"] == "1"
        val moduleVersion = map["module_version"]?.takeIf { it.isNotBlank() }
        val halMd5 = map["hal_md5"].orEmpty()
        val halMounts = map["hal_mounts"]?.toIntOrNull() ?: 0
        val halPatched = halMd5 == PATCHED_MD5 || halMounts > 0
        val palmdRunning = !map["palmd_pid"].isNullOrBlank()
        val halUnsupported = map["hal_unsupported"] == "1"
        val lowLockDis = map["lockdis"] == "1"

        val ksud = map["ksud"].orEmpty()
        val ksuVer = Regex("""ksud\s+([^\s(]+)""").find(ksud)?.groupValues?.getOrNull(1)
        val rootManager = when {
            ksuVer != null -> "KernelSU $ksuVer"
            ksud.isNotBlank() -> "KernelSU"
            else -> "Root (su)"
        }

        val market = map["market"].orEmpty()
        val model = buildString {
            if (market.isNotBlank() && market != Build.MODEL) {
                append(market)
                append(" · ")
            }
            append(Build.MODEL)
            append(" · ")
            append(Build.DEVICE)
        }

        val miuiName = map["miui_name"].orEmpty()
        val miuiInc = map["miui_inc"].orEmpty()
        val osSuffix = listOf(miuiName, miuiInc).firstOrNull { it.isNotBlank() }
            ?.let { if (miuiName.isNotBlank() && miuiInc.isNotBlank() && miuiInc.startsWith(miuiName)) miuiInc else it }
        val osVersion = buildString {
            append("Android ")
            append(Build.VERSION.RELEASE)
            if (!osSuffix.isNullOrBlank()) {
                append(" · ")
                append(osSuffix)
            }
        }

        val kernel = map["uname"]?.takeIf { it.isNotBlank() }
            ?: System.getProperty("os.version")
            ?: "—"

        return ProbeResult(
            rootOk = true,
            moduleInstalled = moduleInstalled,
            moduleDisabled = moduleDisabled,
            moduleVersion = moduleVersion,
            halPatched = halPatched,
            palmdRunning = palmdRunning,
            device = base.copy(
                model = model,
                osVersion = osVersion,
                kernel = kernel,
                rootManager = rootManager,
            ),
            halUnsupported = halUnsupported,
            lowLockDis = lowLockDis,
        )
    }

    fun localDeviceInfo(activity: Activity): DeviceInfo {
        val dm = activity.resources.displayMetrics
        val w = maxOf(dm.widthPixels, dm.heightPixels)
        val h = minOf(dm.widthPixels, dm.heightPixels)
        val appVersion = try {
            val pkg = activity.packageManager.getPackageInfo(activity.packageName, 0)
            pkg.versionName ?: "—"
        } catch (t: Throwable) {
            "—"
        }
        val model = buildString {
            append(Build.MODEL)
            append(" · ")
            append(Build.DEVICE)
        }
        return DeviceInfo(
            model = model,
            osVersion = "Android ${Build.VERSION.RELEASE}",
            kernel = System.getProperty("os.version") ?: "—",
            rootManager = "检测中…",
            screen = "$w × $h · ${dm.densityDpi} dpi",
            appVersion = appVersion,
        )
    }

    /** 调用模块 ctl.sh 快捷开/关服务；成功返回 true。 */
    fun controlService(enable: Boolean): Boolean {
        val action = if (enable) "on" else "off"
        val cmd = "sh /data/adb/modules/$MODULE_ID/scripts/ctl.sh $action"
        return execRoot(cmd, 15000L) != null
    }

    /** 切换笔尖灵敏度增强（低起笔锁距）；成功返回 true。 */
    fun setLowLockDis(enabled: Boolean): Boolean {
        val action = if (enabled) "on" else "off"
        val cmd = "nsenter -t 1 -m sh /data/adb/modules/$MODULE_ID/scripts/ctl.sh lockdis $action"
        return execRoot(cmd, 15000L) != null
    }

    /** 调用模块 ctl.sh 重启服务；mode = all / palmd / hal。成功返回 true。 */
    fun restartService(mode: String): Boolean {
        val cmd = "sh /data/adb/modules/$MODULE_ID/scripts/ctl.sh restart $mode"
        return execRoot(cmd, 20000L) != null
    }

    internal fun execRoot(cmd: String, timeoutMs: Long = 8000L): String? {
        for (su in suPaths) {
            var p: Process? = null
            try {
                p = ProcessBuilder(su, "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val buf = StringBuilder()
                val reader = Thread {
                    try {
                        p.inputStream.bufferedReader().use { br ->
                            var line: String?
                            while (true) {
                                line = br.readLine() ?: break
                                buf.append(line).append('\n')
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
                reader.start()
                val finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    p.destroy()
                    continue
                }
                reader.join(500)
                if (p.exitValue() == 0) return buf.toString()
            } catch (_: Throwable) {
                continue
            } finally {
                p?.destroy()
            }
        }
        return null
    }
}
