package top.hyperpad.touch.data

import android.os.Build
import java.util.concurrent.TimeUnit

interface DeviceIdentityProvider {
    val deviceCode: String
    val marketName: String
}

/** 无需 Root 读取设备代号（Build.DEVICE）与市场名（getprop，超时 800ms）。 */
class AndroidDeviceIdentityProvider : DeviceIdentityProvider {

    override val deviceCode: String = Build.DEVICE.orEmpty()

    override val marketName: String by lazy(LazyThreadSafetyMode.NONE) { readMarketName() }

    private fun readMarketName(): String {
        repeat(GETPROP_MAX_ATTEMPTS) {
            val value = readMarketNameOnce()
            if (value.isNotBlank()) return value
        }
        return ""
    }

    private fun readMarketNameOnce(): String {
        var process: Process? = null
        return try {
            process = ProcessBuilder("getprop", PROP_MARKET_NAME)
                .redirectErrorStream(true)
                .start()
            if (!process.waitFor(GETPROP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroy()
                return ""
            }
            process.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
        } catch (_: Throwable) {
            ""
        } finally {
            process?.destroy()
        }
    }

    private companion object {
        const val PROP_MARKET_NAME = "ro.product.marketname"
        const val GETPROP_TIMEOUT_MS = 800L
        const val GETPROP_MAX_ATTEMPTS = 2
    }
}
