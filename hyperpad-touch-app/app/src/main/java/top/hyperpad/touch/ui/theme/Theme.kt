package top.hyperpad.touch.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** 主题色模式，界面仅开放前三档。 */
enum class ColorMode(val value: Int) {
    SYSTEM(0), LIGHT(1), DARK(2), MONET_SYSTEM(3), MONET_LIGHT(4), MONET_DARK(5), DARK_AMOLED(6);

    companion object {
        fun fromValue(value: Int) = entries.find { it.value == value } ?: SYSTEM
    }
}

val LocalColorMode = staticCompositionLocalOf { ColorMode.SYSTEM.value }

@Composable
fun isDarkTheme(): Boolean = ColorMode.fromValue(LocalColorMode.current).isDarkMode()

@Composable
fun ColorMode.isDarkMode(): Boolean = when (this) {
    ColorMode.LIGHT -> false
    ColorMode.DARK, ColorMode.DARK_AMOLED, ColorMode.MONET_DARK -> true
    else -> isSystemInDarkTheme()
}
