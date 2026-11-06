package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.UserHandle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.openAppMain
import com.vkpdeveloper.ftw.helper.userSerial
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * "What for?" before an app the user picked in Settings > Wellbeing. A soft
 * gate: any answer opens the app, "Just browsing" included. Works the same
 * with AI off; answers stay on the phone.
 */
class WhatForActivity : AppCompatActivity() {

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
        val userSerial = intent.getLongExtra(EXTRA_USER_SERIAL, -1L)
        val className = intent.getStringExtra(EXTRA_CLASS)
        val store = WhatForStore(this)
        val recent = store.recentReasons(packageName)

        fun open(reason: String) {
            store.record(packageName, reason)
            if (reason.isNotBlank()) PurposeWatch.afterReason(packageName, reason)
            openAppMain(packageName, userSerial, className)
            finish()
        }

        setContent {
            FtwTheme {
                WhatForScreen(recent = recent, onAnswer = ::open)
            }
        }
    }

    companion object {
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_USER_SERIAL = "user_serial"
        private const val EXTRA_CLASS = "class_name"

        fun intent(context: Context, packageName: String, user: UserHandle?, className: String?): Intent =
            Intent(context, WhatForActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_USER_SERIAL, context.userSerial(user))
                .putExtra(EXTRA_CLASS, className)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

@Composable
private fun WhatForScreen(recent: List<String>, onAnswer: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val ink = FtwTheme.colors.primary
    val fieldStyle = FtwTheme.typography.textMedium.copy(color = ink)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryInverse)
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 28.dp, vertical = 40.dp),
    ) {
        Spacer(Modifier.weight(1f))
        FtwText(text = "What for?", style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(20.dp))
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = fieldStyle,
            cursorBrush = SolidColor(ink),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onAnswer(text) }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .padding(vertical = 8.dp),
            decorationBox = { inner ->
                if (text.isEmpty()) FtwText(text = "A word or two", style = fieldStyle, alpha = 0.4f)
                inner()
            },
        )
        Spacer(Modifier.height(16.dp))
        recent.forEach { reason ->
            Row(reason, alpha = 0.7f) { onAnswer(reason) }
        }
        Row("Just browsing", alpha = 0.45f) { onAnswer("") }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun Row(text: String, alpha: Float, onClick: () -> Unit) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textMedium,
        alpha = alpha,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
    )
}
