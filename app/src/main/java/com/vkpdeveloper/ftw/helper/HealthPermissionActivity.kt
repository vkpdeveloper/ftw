package com.vkpdeveloper.ftw.helper

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.health.connect.client.PermissionController
import com.vkpdeveloper.ftw.data.Prefs

/**
 * Standalone (launchMode=standard) activity that requests Health Connect
 * READ_STEPS permission. Mirrors [com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity]:
 * MainActivity is launchMode="singleTask" + HOME launcher, so launching the
 * HC permission contract from a fragment loses the back stack on return.
 * This activity owns the contract and writes the resulting pref, so the
 * launcher state is untouched.
 */
class HealthPermissionActivity : ComponentActivity() {

    /** With [EXTRA_SLEEP], asks for sleep (N95) and turns the brief's sleep line back off if refused. */
    private val sleep get() = intent.getBooleanExtra(EXTRA_SLEEP, false)

    companion object {
        const val EXTRA_SLEEP = "sleep"
    }

    private val launcher = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        val prefs = Prefs(this)
        if (sleep) {
            if (!granted.containsAll(HealthSleep.READ_SLEEP_PERMISSION)) {
                prefs.lifeConfig = prefs.lifeConfig.copy(briefSleep = false)
                showToast("Sleep stays off")
            }
            finish()
            return@registerForActivityResult
        }
        if (granted.containsAll(HealthSteps.READ_STEPS_PERMISSION)) {
            prefs.glanceShowSteps = true
            showToast("Steps enabled")
        } else {
            prefs.glanceShowSteps = false
            android.util.Log.w("HealthPerm", "granted=$granted required=${HealthSteps.READ_STEPS_PERMISSION}")
            showToast("Health Connect permission denied (got: $granted)")
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val status = HealthSteps.sdkStatusLabel(this)
        android.util.Log.i("HealthPerm", "sdk status: $status")
        if (!HealthSteps.isAvailable(this)) {
            showToast("Health Connect: $status")
            finish()
            return
        }
        runCatching { launcher.launch(if (sleep) HealthSleep.READ_SLEEP_PERMISSION else HealthSteps.READ_STEPS_PERMISSION) }
            .onFailure {
                android.util.Log.e("HealthPerm", "launch failed", it)
                showToast("Could not request HC permission: ${it.message}")
                finish()
            }
    }
}
