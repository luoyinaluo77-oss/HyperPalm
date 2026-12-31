package top.hyperpad.touch.data

import android.util.Base64

data class ScopeEntry(
    val enabled: Boolean = false,
    val fallback: String = ScopeConfig.FALLBACK_CASUAL,
)

data class ScopeConfig(
    val global: Boolean = true,
    val entries: Map<String, ScopeEntry> = emptyMap(),
) {
    fun entry(pkg: String): ScopeEntry =
        entries[pkg] ?: ScopeEntry(enabled = false, fallback = FALLBACK_CASUAL)

    fun withEntry(pkg: String, entry: ScopeEntry): ScopeConfig =
        copy(entries = entries + (pkg to entry))

    fun enabledPackages(): List<String> =
        entries.filterValues { it.enabled }.keys.sorted()

    companion object {
        const val FALLBACK_CASUAL = "casual"
        const val FALLBACK_STOCK = "stock"
        const val RECOMMENDED_PACKAGE = "com.miui.notes"
        const val CONF_PATH = "/data/adb/hyperpad_touch/scope.conf"

        fun default(): ScopeConfig = ScopeConfig(
            global = true,
            entries = mapOf(RECOMMENDED_PACKAGE to ScopeEntry(enabled = true, fallback = FALLBACK_CASUAL)),
        )
    }
}

/** scope.conf 读写：首行 global <1|0>，其余每行 <package> <0|1> <casual|stock>。 */
object ScopeStore {

    fun parse(text: String): ScopeConfig {
        var global = true
        val map = LinkedHashMap<String, ScopeEntry>()
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(Regex("\\s+"))
            if (parts[0] == "global" && parts.size >= 2) {
                global = parts[1] != "0"
            } else if (parts.size >= 2) {
                val enabled = parts[1] == "1"
                val fallback = if (parts.getOrNull(2) == "stock") "stock" else "casual"
                map[parts[0]] = ScopeEntry(enabled, fallback)
            }
        }
        return ScopeConfig(global, map)
    }

    fun serialize(cfg: ScopeConfig): String = buildString {
        append("# HyperPalm scope config\n")
        append("global ").append(if (cfg.global) "1" else "0").append('\n')
        cfg.entries.toSortedMap().forEach { (pkg, entry) ->
            append(pkg)
                .append(' ')
                .append(if (entry.enabled) "1" else "0")
                .append(' ')
                .append(if (entry.fallback == "stock") "stock" else "casual")
                .append('\n')
        }
    }

    /** 读取失败或文件为空时返回 null，避免覆盖调用方当前配置。 */
    fun read(): ScopeConfig? {
        val out = SystemProbe.execRoot("cat ${ScopeConfig.CONF_PATH} 2>/dev/null || true")
        if (out.isNullOrBlank()) return null
        return parse(out)
    }

    /** 通过 root 原子替换写入 scope.conf。 */
    fun write(cfg: ScopeConfig): Boolean {
        val b64 = Base64.encodeToString(serialize(cfg).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cmd = "mkdir -p /data/adb/hyperpad_touch && " +
            "printf '%s' '$b64' | base64 -d > '${ScopeConfig.CONF_PATH}.tmp' && " +
            "chmod 644 '${ScopeConfig.CONF_PATH}.tmp' && " +
            "mv '${ScopeConfig.CONF_PATH}.tmp' '${ScopeConfig.CONF_PATH}'"
        return SystemProbe.execRoot(cmd, 8000L) != null
    }
}
