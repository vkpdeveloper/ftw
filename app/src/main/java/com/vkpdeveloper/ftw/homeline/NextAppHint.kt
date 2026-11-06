package com.vkpdeveloper.ftw.homeline

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ranker.AppOpen
import com.vkpdeveloper.ftw.ranker.RankerDatabase
import com.vkpdeveloper.ftw.ranker.TransitionRecord
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * N49: the app the user is very likely to open next, from what they opened
 * from the drawer: right after another app (a strong chain), or at this time
 * of day. Only when one app clearly leads, and never one already in Essentials.
 */
object NextAppRules {
    const val MIN_WINDOW = 8
    const val MIN_SHARE = 0.45
    const val MIN_CHAIN = 5
    const val CHAIN_SHARE = 0.6
    private const val CHAIN_FRESH_MS = 15 * 60_000L
    private const val WINDOW_MIN = 60

    fun pick(opens: List<AppOpen>, chainFrom: (String) -> List<TransitionRecord>, now: Long, exclude: Set<String>): String? {
        val last = opens.maxByOrNull { it.timestamp }
        if (last != null && now - last.timestamp in 0..CHAIN_FRESH_MS) {
            val chain = chainFrom(last.itemId).filter { it.nextItem != last.itemId }
            val total = chain.sumOf { it.count }
            val top = chain.maxByOrNull { it.count }
            if (top != null && top.count >= MIN_CHAIN && top.count.toDouble() / total >= CHAIN_SHARE && top.nextItem !in exclude) {
                return top.nextItem
            }
        }
        val nowMinute = minuteOfDay(now)
        val weekend = isWeekend(now)
        val window = opens.filter {
            val diff = Math.floorMod(minuteOfDay(it.timestamp) - nowMinute, 24 * 60)
            minOf(diff, 24 * 60 - diff) <= WINDOW_MIN && isWeekend(it.timestamp) == weekend
        }
        if (window.size < MIN_WINDOW) return null
        val (top, count) = window.groupingBy { it.itemId }.eachCount().maxByOrNull { it.value } ?: return null
        return top.takeIf { count.toDouble() / window.size >= MIN_SHARE && it !in exclude }
    }

    private fun minuteOfDay(at: Long): Int = Calendar.getInstance().run {
        timeInMillis = at
        get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE)
    }

    private fun isWeekend(at: Long): Boolean = Calendar.getInstance().run {
        timeInMillis = at
        get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
    }
}

object NextApp {
    private const val HISTORY_MS = 28L * 24 * 3_600_000L

    /** The package to hint and its label, or null. AI on and the setting on only. */
    suspend fun guess(context: Context, exclude: Set<String>, now: Long = System.currentTimeMillis()): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            if (!AiGate.isOn(context) || !Prefs(context).lifeConfig.nextAppHint) return@withContext null
            val db = RankerDatabase.getInstance(context)
            val opens = db.selectionEventDao().appOpensSince(now - HISTORY_MS)
            val chains = opens.maxByOrNull { it.timestamp }?.let { db.transitionDao().getTransitionsFrom(it.itemId) }.orEmpty()
            val pkg = NextAppRules.pick(opens, { chains }, now, exclude) ?: return@withContext null
            val pm = context.packageManager
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
                ?: return@withContext null
            if (pm.getLaunchIntentForPackage(pkg) == null) return@withContext null
            pkg to label
        }
}

/** The hint for home, refreshed each time home shows. */
@Composable
fun rememberNextApp(exclude: Set<String>): Pair<String, String>? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var guess by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(exclude) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            guess = runCatching { NextApp.guess(context, exclude) }.getOrNull()
        }
    }
    return guess
}

/** One muted app name under the last Essential, not a slot: tap opens it. */
@Composable
fun NextAppHintRow(packageName: String, label: String, textAlign: TextAlign, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Box(modifier.fillMaxWidth()) {
        FtwText(
            text = label,
            style = FtwTheme.typography.appName,
            alpha = 0.35f,
            textAlign = textAlign,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    context.packageManager.getLaunchIntentForPackage(packageName)?.let {
                        runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
                .padding(horizontal = 18.dp, vertical = 6.dp),
        )
    }
}
