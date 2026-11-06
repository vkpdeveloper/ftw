package com.vkpdeveloper.ftw.briefs

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.MarkdownText
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A markdown file from the FTW folder (the weekly review), read in FTW. The
 * review's "Try this" gets a button that applies it.
 */
class ReportActivity : AppCompatActivity() {

    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale = Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run {
            finish()
            return
        }
        setContent {
            FtwTheme { ReportScreen(uri) }
        }
    }

    companion object {
        fun intent(context: Context, uri: Uri): Intent = Intent(context, ReportActivity::class.java).setData(uri)
    }
}

@Composable
private fun ReportScreen(uri: Uri) {
    val context = LocalContext.current
    val text by produceState<String?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
        }
    }
    var tryThis by remember { mutableStateOf(WeekReview.pendingTry(context)) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryInverse)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        val body = text
        if (body == null) {
            FtwText(text = "This file can't be read.", style = FtwTheme.typography.textMedium, alpha = 0.6f)
        } else {
            MarkdownText(markdown = body, color = FtwTheme.colors.primary, modifier = Modifier.fillMaxWidth())
        }
        val pending = tryThis
        if (pending != null && body != null && pending.text in body) {
            Spacer(Modifier.height(20.dp))
            SolidButton("Turn it on", modifier = Modifier.fillMaxWidth()) {
                WeekReview.applyTry(context, pending)
                tryThis = null
            }
        }
    }
}
