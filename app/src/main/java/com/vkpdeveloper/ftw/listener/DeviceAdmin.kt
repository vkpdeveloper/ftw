package com.vkpdeveloper.ftw.listener

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.R

class DeviceAdmin : DeviceAdminReceiver() {
    fun onEnabled(intent: Intent?, context: Context) {
        super.onEnabled(context, intent!!)
        context.showToast(R.string.enabled)
    }

    fun onDisabled(intent: Intent?, context: Context) {
        super.onDisabled(context, intent!!)
        context.showToast(R.string.enabled)
    }
}