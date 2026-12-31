package top.hyperpad.touch.data

import android.util.Base64

data class LogSettings(
    val worklog: Boolean = false,
    val strokelog: Boolean = false,
)

data class AlgoSettings(
    val zoneRMin: Int = 26000,
    val zoneRMax: Int = 65000,
    val wFringe: Int = 100,
    val wCore: Int = 500,
    val weightDecayMs: Int = 300,
    val palmHoldMs: Int = 400,
    val edgeBand: Int = 8000,
) {
    companion object {
        val DEFAULT = AlgoSettings()
    }
}

/** 开发者选项配置读写（log.conf / algo.conf），通过 root 原子写入。 */
object DevStore {

    const val LOG_CONF_PATH = "/data/adb/hyperpad_touch/log.conf"
    const val ALGO_CONF_PATH = "/data/adb/hyperpad_touch/algo.conf"

    fun readLog(): LogSettings {
        val text = SystemProbe.execRoot("cat $LOG_CONF_PATH 2>/dev/null || true").orEmpty()
        if (text.isBlank()) return LogSettings()
        var work = false
        var stroke = false
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split("=", limit = 2)
            if (parts.size == 2) {
                when (parts[0].trim()) {
                    "worklog" -> work = parts[1].trim() == "1"
                    "strokelog" -> stroke = parts[1].trim() == "1"
                }
            }
        }
        return LogSettings(worklog = work, strokelog = stroke)
    }

    fun writeLog(settings: LogSettings): Boolean {
        val text = buildString {
            append("# HyperPalm 日志开关（默认关闭）\n")
            append("# worklog=1   工作日志\n")
            append("# strokelog=1 笔迹日志（需重启 palmd）\n")
            append("worklog=").append(if (settings.worklog) "1" else "0").append('\n')
            append("strokelog=").append(if (settings.strokelog) "1" else "0").append('\n')
        }
        return writeAtomic(LOG_CONF_PATH, text)
    }

    fun readAlgo(): AlgoSettings {
        val base = AlgoSettings.DEFAULT
        val text = SystemProbe.execRoot("cat $ALGO_CONF_PATH 2>/dev/null || true").orEmpty()
        if (text.isBlank()) return base
        val map = HashMap<String, Int>()
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split("=", limit = 2)
            if (parts.size == 2) {
                parts[1].trim().toIntOrNull()?.let { map[parts[0].trim()] = it }
            }
        }
        return AlgoSettings(
            zoneRMin = map["zone_r_min"] ?: base.zoneRMin,
            zoneRMax = map["zone_r_max"] ?: base.zoneRMax,
            wFringe = map["w_fringe"] ?: base.wFringe,
            wCore = map["w_core"] ?: base.wCore,
            weightDecayMs = map["weight_decay_ms"] ?: base.weightDecayMs,
            palmHoldMs = map["palm_hold_ms"] ?: base.palmHoldMs,
            edgeBand = map["edge_band"] ?: base.edgeBand,
        )
    }

    /** 写入自定义权重并发送 SIGHUP 通知 palmd 热重载。 */
    fun writeAlgo(settings: AlgoSettings): Boolean {
        val text = buildString {
            append("# HyperPalm 规则权重参数（删除本文件即恢复内置默认值）\n")
            append("zone_r_min=").append(settings.zoneRMin).append('\n')
            append("zone_r_max=").append(settings.zoneRMax).append('\n')
            append("w_fringe=").append(settings.wFringe).append('\n')
            append("w_core=").append(settings.wCore).append('\n')
            append("weight_decay_ms=").append(settings.weightDecayMs).append('\n')
            append("palm_hold_ms=").append(settings.palmHoldMs).append('\n')
            append("edge_band=").append(settings.edgeBand).append('\n')
        }
        return writeAtomic(ALGO_CONF_PATH, text) && reloadPalmd()
    }

    fun resetAlgo(): Boolean {
        val cmd = "rm -f $ALGO_CONF_PATH && " + reloadCommand()
        return SystemProbe.execRoot(cmd, 8000L) != null
    }

    fun reloadPalmd(): Boolean = SystemProbe.execRoot(reloadCommand(), 8000L) != null

    private fun reloadCommand(): String =
        "pid=\$(pidof palmd-arm64 2>/dev/null); [ -n \"\$pid\" ] && kill -HUP \$pid 2>/dev/null; true"

    private fun writeAtomic(path: String, text: String): Boolean {
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cmd = "mkdir -p /data/adb/hyperpad_touch && " +
            "printf '%s' '$b64' | base64 -d > '${path}.tmp' && " +
            "chmod 644 '${path}.tmp' && mv '${path}.tmp' '${path}'"
        return SystemProbe.execRoot(cmd, 8000L) != null
    }
}
