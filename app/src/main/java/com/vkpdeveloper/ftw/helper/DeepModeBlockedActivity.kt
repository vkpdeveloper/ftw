package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/**
 * What a blocked app shows during deep mode: when it opens again and one way
 * back. Raised from the drawer and by the accessibility service, over the app.
 */
class DeepModeBlockedActivity : AppCompatActivity() {

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backToWork()
        })
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render()
    }

    private fun render() {
        val endsAt = DeepModeManager.endsAt(this)
        if (endsAt == null) {
            finish()
            return
        }
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "This app"
        setContent {
            FtwTheme {
                BlockedScreen(
                    title = "$label opens at ${DeepModeManager.clock(this, endsAt)}",
                    goal = Prefs(this).deepModeGoal,
                    endsAt = endsAt,
                    onBack = ::backToWork,
                    onEnded = ::finish,
                )
            }
        }
    }

    private fun backToWork() {
        goHome()
        finish()
    }

    companion object {
        private const val EXTRA_LABEL = "label"

        fun intent(context: Context, label: String?): Intent =
            Intent(context, DeepModeBlockedActivity::class.java)
                .putExtra(EXTRA_LABEL, label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

@Composable
private fun BlockedScreen(title: String, goal: String, endsAt: Long, onBack: () -> Unit, onEnded: () -> Unit) {
    // Steps aside once the session is over, so the app it covered is free again.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(endsAt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay((endsAt - System.currentTimeMillis()).coerceAtLeast(0L))
            onEnded()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryInverse)
            .navigationBarsPadding()
            .padding(horizontal = 28.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(bottom = 96.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FtwText(text = title, style = FtwTheme.typography.textLarge, textAlign = TextAlign.Center)
            if (goal.isNotBlank()) {
                FtwText(
                    text = goal,
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans50,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
        SolidButton(
            text = "Back to work",
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 32.dp),
        )
    }
}
