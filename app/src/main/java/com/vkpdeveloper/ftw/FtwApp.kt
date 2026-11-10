package com.vkpdeveloper.ftw

import android.app.Application
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsWorker
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager

class FtwApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // Debug only: `adb shell run-as com.vkpdeveloper.ftw.debug touch files/strict_mode`
        // logs every disk or network call on the main thread (logcat -s StrictMode).
        if (BuildConfig.DEBUG && java.io.File(filesDir, "strict_mode").exists()) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()
            )
        }
        // First, so a user who turned sharing off never starts the SDK.
        com.vkpdeveloper.ftw.analytics.Analytics.start(this)
        Prefs(this).dropRetiredHiddenAppKeys()
        AppIndex.start(this)
        CodexModelsWorker.sync(this)
        com.vkpdeveloper.ftw.profiles.ProfileAuto.start(this)
        DeepModeManager.restore(this)
        com.vkpdeveloper.ftw.ai.AiSurfaces.start(this)
        // Computers: listen for paired computers while the switch is on.
        com.vkpdeveloper.ftw.link.Link.sync(this)
        com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository.warm(this)
    }
}
