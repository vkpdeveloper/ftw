package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.link.DevRecordRules
import com.vkpdeveloper.ftw.link.DevRecorder
import com.vkpdeveloper.ftw.link.DevRecordings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Labs > Dev Mode > Recordings: the videos Record while testing
 * saved on this phone ([DevRecorder]), newest first, each with its size and
 * Delete. Tapping one plays it. The last 20 are kept.
 */
@Composable
internal fun DevRecordingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by DevRecorder.version.collectAsStateWithLifecycle()
    var resumed by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<DevRecordings.Entry>>(emptyList()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }
    LaunchedEffect(version, resumed) {
        items = withContext(Dispatchers.IO) { DevRecordings.list(context.applicationContext) }
    }
    SettingsCard(label = "Recordings") {
        if (DevRecorder.recording()) {
            ActionRow("Recording now", "Stop", subtitle = "Saves the video here.") { DevRecorder.stop(context) }
        }
        if (items.isEmpty()) {
            SettingsNote("Record while testing, on a test app's sheet, records your screen to a video on this phone. Android asks you each time, and a notification shows while it records. They stay on this phone; the last ${DevRecordRules.KEEP} are kept.")
        } else {
            // Android 9 and older: CalmOS's own folder, which a Files app may not show.
            val where = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Movies/${DevRecordRules.FOLDER}" else "CalmOS's own folder on this phone"
            SettingsNote("Saved in $where. Only the last ${DevRecordRules.KEEP} are kept.")
        }
        for (item in items) {
            val subtitle = "${DevRecordRules.bytes(item.bytes)} · ${DateUtils.formatDateTime(context, item.modifiedMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)}"
            SettingsItem(
                title = item.name.removeSuffix(".mp4"),
                subtitle = subtitle,
                onClick = {
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(view) }.onFailure {
                        Toast.makeText(context, "No app here plays videos", Toast.LENGTH_SHORT).show()
                    }
                },
            ) {
                Spacer(Modifier.width(12.dp))
                PillButton("Delete") {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { DevRecordings.delete(context.applicationContext, item.uri) }
                        val why = if (item.file == null) "Couldn't delete it. Delete it in your Files app." else "Couldn't delete it. Try again."
                        if (!ok) Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}
