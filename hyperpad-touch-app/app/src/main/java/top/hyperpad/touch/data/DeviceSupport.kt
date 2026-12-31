package top.hyperpad.touch.data

/** 机型适配记录：同时校验 deviceCode 与 marketName（支持英文别名）。 */
data class SupportedDevice(
    val deviceCode: String,
    val marketName: String,
    val displayName: String,
    val marketNameAliases: Set<String> = emptySet(),
) {
    fun matches(identity: DeviceIdentityProvider): Boolean {
        if (identity.deviceCode != deviceCode) return false
        val current = identity.marketName.trim()
        return current == marketName || current in marketNameAliases
    }
}

object SupportedDevices {
    val all: List<SupportedDevice> = listOf(
        SupportedDevice(
            deviceCode = "yupei",
            marketName = "小米平板 8",
            displayName = "小米平板 8",
            marketNameAliases = setOf("Xiaomi Pad 8"),
        ),
    )
}

interface DeviceSupportChecker {
    fun isCurrentDeviceSupported(): Boolean
    fun supportedDevices(): List<SupportedDevice>
}

class DefaultDeviceSupportChecker(
    private val identity: DeviceIdentityProvider,
    private val devices: List<SupportedDevice> = SupportedDevices.all,
) : DeviceSupportChecker {

    override fun isCurrentDeviceSupported(): Boolean = devices.any { it.matches(identity) }

    override fun supportedDevices(): List<SupportedDevice> = devices
}
