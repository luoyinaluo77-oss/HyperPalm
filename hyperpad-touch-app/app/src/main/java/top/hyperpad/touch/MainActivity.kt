package top.hyperpad.touch

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import top.hyperpad.touch.data.AppPrefs
import top.hyperpad.touch.data.SharedPrefsNoticePreferences
import top.hyperpad.touch.ui.onboarding.OnboardingHost
import top.hyperpad.touch.ui.screen.HyperPadRoot
import top.hyperpad.touch.ui.screen.MainUiState
import top.hyperpad.touch.ui.theme.AppMiuixTheme
import top.hyperpad.touch.ui.theme.LocalColorMode
import top.hyperpad.touch.ui.theme.isDarkMode

class MainActivity : ComponentActivity() {

    private var uiState: MainUiState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = MainUiState(this)
        uiState = state

        val noticePreferences = SharedPrefsNoticePreferences(
            getSharedPreferences(AppPrefs.FILE_NAME, Context.MODE_PRIVATE),
        )

        setContent {
            val darkMode = state.colorMode.isDarkMode()

            DisposableEffect(darkMode) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    ) { darkMode },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    ) { darkMode },
                )
                window.isNavigationBarContrastEnforced = false
                onDispose { }
            }

            CompositionLocalProvider(LocalColorMode provides state.colorMode.value) {
                AppMiuixTheme(colorMode = state.colorMode) {
                    OnboardingHost(
                        activity = this@MainActivity,
                        noticePreferences = noticePreferences,
                    ) { onPreviewNotices ->
                        HyperPadRoot(
                            activity = this@MainActivity,
                            state = state,
                            onPreviewNotices = onPreviewNotices,
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        uiState?.setForeground(true)
    }

    override fun onPause() {
        uiState?.setForeground(false)
        super.onPause()
    }
}
