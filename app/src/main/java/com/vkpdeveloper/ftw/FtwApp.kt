package com.vkpdeveloper.ftw

import android.app.Application
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsWorker
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager

class FtwApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // First, so a user who turned sharing off never starts the SDK.
        com.vkpdeveloper.ftw.analytics.Analytics.start(this)
        Prefs(this).dropRetiredHiddenAppKeys()
        AppIndex.start(this)
        CodexModelsWorker.sync(this)
        com.vkpdeveloper.ftw.profiles.ProfileAuto.start(this)
        DeepModeManager.restoreNotification(this)
        com.vkpdeveloper.ftw.ai.AiSurfaces.start(this)
    }
}
