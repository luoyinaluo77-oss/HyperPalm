package top.hyperpad.touch.data

import android.content.SharedPreferences

interface NoticePreferences {
    val disclaimerAccepted: Boolean

    fun setDisclaimerAccepted()
}

class SharedPrefsNoticePreferences(
    private val prefs: SharedPreferences,
) : NoticePreferences {

    override val disclaimerAccepted: Boolean
        get() = prefs.getBoolean(KEY_DISCLAIMER_ACCEPTED, false)

    override fun setDisclaimerAccepted() {
        prefs.edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, true).apply()
    }

    private companion object {
        const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted"
    }
}
