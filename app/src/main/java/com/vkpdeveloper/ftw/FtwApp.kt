package com.vkpdeveloper.ftw

import android.app.Application
import com.vkpdeveloper.ftw.chatgpt.network.CodexModelsWorker
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppIndex

class FtwApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Prefs(this).dropRetiredHiddenAppKeys()
        AppIndex.start(this)
        CodexModelsWorker.sync(this)
        com.vkpdeveloper.ftw.profiles.ProfileAuto.start(this)
    }
}
