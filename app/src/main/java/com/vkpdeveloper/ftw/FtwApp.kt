package com.vkpdeveloper.ftw

import android.app.Application
import com.vkpdeveloper.ftw.helper.AppIndex

class FtwApp : Application() {

    override fun onCreate() {
        super.onCreate()
        AppIndex.start(this)
    }
}
