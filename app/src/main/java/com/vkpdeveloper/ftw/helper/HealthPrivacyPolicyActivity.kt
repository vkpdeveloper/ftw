package com.vkpdeveloper.ftw.helper

import android.app.Activity
import android.os.Bundle

/**
 * Stub privacy-policy activity for Health Connect. HC on Android 14+
 * (and Play-installed HC) refuses to grant permissions unless the requesting
 * app declares an activity that handles ACTION_SHOW_PERMISSIONS_RATIONALE.
 * The activity itself can be minimal — HC only checks it exists.
 */
class HealthPrivacyPolicyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showToast("CalmOS reads only your daily step count from Health Connect.")
        finish()
    }
}
