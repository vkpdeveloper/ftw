package com.vkpdeveloper.ftw

import android.app.Application
import android.content.ComponentCallbacks2
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsWorker
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.clearAttachmentBitmaps
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.clearThumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.work.Configuration
import androidx.work.WorkManager

class FtwApp : Application(), Configuration.Provider {

    // The manifest takes WorkManager out of the start-up provider, so its first use starts it with this.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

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
        DeepModeManager.restore(this)
        com.vkpdeveloper.ftw.ai.AiSurfaces.start(this)
        // Computers: listen for paired computers while the switch is on.
        com.vkpdeveloper.ftw.link.Link.sync(this)
        // Most process starts are background wakes (an SMS, an alarm, the
        // notification listener or accessibility service rebinding), so none
        // of this sits on the main thread before the first frame.
        val app = this
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            // On every start, as before: this is also when it puts back jobs a force stop dropped.
            WorkManager.getInstance(app)
            // A share's sound that never ended (a crash or a kill) left the media volume at 0.
            com.vkpdeveloper.ftw.link.PhoneMute.restoreLeftover(app)
            com.vkpdeveloper.ftw.link.RetiredSecrets.cleanUp(app)
            CodexModelsWorker.sync(app)
            com.vkpdeveloper.ftw.profiles.ProfileAuto.start(app)
            com.vkpdeveloper.ftw.ai.AiSurfaces.syncIfUpdated(app)
            com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository.warm(app)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearAttachmentBitmaps()
            clearThumbnails()
        }
    }
}
