package com.vkpdeveloper.ftw.pausedapps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.activity.compose.setContent
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * The wait screen for a paused app. Reached from the drawer, and from the
 * accessibility service whenever a paused app surfaces through any other door
 * (Play Store "Open", Settings, recents, a notification) before its wait is
 * over. Tapping "Never mind" is the primary action on purpose: an easy exit is
 * what makes the pause work.
 */
class PausedAppActivity : AppCompatActivity() {

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale = Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)

        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        if (packageName.isNullOrBlank()) {
            finish()
            return
        }
        val label = intent.getStringExtra(EXTRA_LABEL) ?: packageName
        val userSerial = intent.getLongExtra(EXTRA_USER_SERIAL, -1L)
        val store = PausedAppsStore(this)
        // Only a deliberate open (drawer, search) starts the wait. When the
        // service raises this screen over an app whose open time ran out, the
        // user has to ask again from the launcher.
        if (!intent.getBooleanExtra(EXTRA_FROM_SERVICE, false)) store.request(packageName)

        setContent {
            FtwTheme {
                ToastHost()
                PausedAppScreen(
                    label = label,
                    store = store,
                    packageName = packageName,
                    onNeverMind = { goHome() },
                    onOpen = {
                        openApp(packageName, userSerial)
                        finish()
                    },
                )
            }
        }
    }

    /** Leave the paused app behind too, not just this screen. */
    private fun goHome() {
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    private fun openApp(packageName: String, userSerial: Long) {
        val launcher = getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val user = resolveUser(userSerial)
        val activities = launcher.getActivityList(packageName, user)
        val component = activities.lastOrNull()?.componentName ?: return
        runCatching { launcher.startMainActivity(component, user, null, null) }
    }

    private fun resolveUser(serial: Long): UserHandle {
        if (serial < 0L) return Process.myUserHandle()
        val userManager = getSystemService(Context.USER_SERVICE) as UserManager
        return userManager.getUserForSerialNumber(serial) ?: Process.myUserHandle()
    }

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_USER_SERIAL = "user_serial"
        private const val EXTRA_FROM_SERVICE = "from_service"

        fun intent(
            context: Context,
            packageName: String,
            label: String?,
            user: UserHandle?,
            fromService: Boolean = false,
        ): Intent {
            val serial = user?.let {
                (context.getSystemService(Context.USER_SERVICE) as UserManager).getSerialNumberForUser(it)
            } ?: -1L
            return Intent(context, PausedAppActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_LABEL, label)
                .putExtra(EXTRA_USER_SERIAL, serial)
                .putExtra(EXTRA_FROM_SERVICE, fromService)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        fun componentName(context: Context): ComponentName =
            ComponentName(context, PausedAppActivity::class.java)
    }
}

@Composable
private fun PausedAppScreen(
    label: String,
    store: PausedAppsStore,
    packageName: String,
    onNeverMind: () -> Unit,
    onOpen: () -> Unit,
) {
    var state by remember { mutableStateOf(store.state(packageName)) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            state = store.state(packageName)
            tick++
            delay(1_000)
        }
    }
    val current = state

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryInverse)
            .padding(horizontal = 28.dp, vertical = 48.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(text = label, style = FtwTheme.typography.textLarge)
            Spacer(Modifier.height(12.dp))
            val status = when (current) {
                is PausedAppGate.State.Waiting -> "Opens in ${formatRemaining(current.remainingMillis)}"
                is PausedAppGate.State.Unlocked -> "Open for ${formatRemaining(current.untilMillis - System.currentTimeMillis())}"
                PausedAppGate.State.Locked -> "Time is up. Open it again from the launcher to start a new wait."
            }
            FtwText(
                text = status,
                style = FtwTheme.typography.textMedium,
                color = FtwTheme.colors.primaryTrans50,
            )
            Spacer(Modifier.height(56.dp))
            FtwText(
                text = "Never mind",
                style = FtwTheme.typography.textLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNeverMind)
                    .padding(vertical = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (current is PausedAppGate.State.Unlocked) {
                Spacer(Modifier.height(8.dp))
                FtwText(
                    text = "Open",
                    style = FtwTheme.typography.textMedium,
                    color = FtwTheme.colors.primaryTrans50,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpen)
                        .padding(vertical = 12.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            } else if (current is PausedAppGate.State.Waiting) {
                Spacer(Modifier.height(8.dp))
                FtwText(
                    text = "You can leave. Come back when it is ready.",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans50,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                )
            }
        }
    }
}

private fun formatRemaining(millis: Long): String {
    val totalSeconds = (millis + 999) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
