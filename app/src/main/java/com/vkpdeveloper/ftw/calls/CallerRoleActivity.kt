package com.vkpdeveloper.ftw.calls

import android.app.Activity
import android.app.role.RoleManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast

/**
 * Asks Android to let FTW screen calls (N93). The role request has to come
 * from an activity result, so it lives here like the Health Connect ask.
 * A refusal turns the setting back off.
 */
class CallerRoleActivity : ComponentActivity() {
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK && !CallerHints.roleHeld(this)) turnOff()
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (CallerHints.roleHeld(this)) {
            finish()
            return
        }
        val roles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getSystemService(RoleManager::class.java) else null
        if (roles == null || !roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
            showToast("This phone doesn't let apps screen calls")
            turnOff()
            finish()
            return
        }
        runCatching { launcher.launch(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)) }
            .onFailure {
                turnOff()
                finish()
            }
    }

    private fun turnOff() {
        val prefs = Prefs(this)
        prefs.lifeConfig = prefs.lifeConfig.copy(callerHints = false)
    }
}
