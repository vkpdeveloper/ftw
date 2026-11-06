package com.vkpdeveloper.ftw.wellbeing

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.goHome

object PurposeRules {
    const val MORE_MINUTES = 10
    val MINUTE_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60)
    const val DEFAULT_MINUTES = 20

    fun stillOnPurposeText(minutes: Int, label: String, reason: String?): String =
        if (reason.isNullOrBlank()) "$minutes min on $label. Still on purpose?"
        else "$minutes min on $label. Still on \"${reason.trim()}\"?"

    fun doneText(reason: String): String = "Done with ${reason.trim()}?"
}

/**
 * Follows the app in front (from the accessibility service's window changes,
 * package names only) to time the two wellbeing pills: "Done with ...?"
 * after a stated reason, and "Still on purpose?" after the minutes set for
 * that app. Leaving the app cancels both.
 */
object PurposeWatch {
    private val handler = Handler(Looper.getMainLooper())
    private var current: String? = null
    private var since = 0L
    private var minutesShown = 0
    private val pending = mutableListOf<Runnable>()

    /** A reason just given on "What for?", waiting for its app to come up. */
    private var doneFor: Pair<String, String>? = null

    /** Every activity change in front, from the accessibility service. Main thread. */
    fun onForeground(context: Context, pkg: String) {
        if (pkg == current) return
        cancelAll()
        WellbeingPill.hide()
        current = pkg
        since = System.currentTimeMillis()
        minutesShown = 0
        val app = context.applicationContext
        doneFor?.takeIf { it.first == pkg }?.let { (_, reason) ->
            doneFor = null
            post(WhatForRules.DONE_CHECK_MS) {
                if (current != pkg) return@post
                WellbeingPill.show(app, PurposeRules.doneText(reason), listOf(PillAction("Close") { app.goHome() }))
            }
        }
        val minutes = Prefs(context).lifeConfig.purposeCheck[pkg] ?: return
        scheduleStillOnPurpose(app, pkg, minutes)
    }

    /** After "What for?" got a reason: the done line shows once the app has been in front a while. */
    fun afterReason(pkg: String, reason: String) {
        doneFor = pkg to reason
    }

    private fun scheduleStillOnPurpose(app: Context, pkg: String, afterMinutes: Int) {
        post(afterMinutes * 60_000L) {
            if (current != pkg) return@post
            minutesShown += afterMinutes
            val reason = WhatForStore(app).log().lastOrNull { it.pkg == pkg && it.at >= since - WhatForRules.PASS_MS }?.reason
            val text = PurposeRules.stillOnPurposeText(minutesShown, label(app, pkg), reason)
            WellbeingPill.show(
                app,
                text,
                listOf(
                    PillAction("Yes, ${PurposeRules.MORE_MINUTES} more") { scheduleStillOnPurpose(app, pkg, PurposeRules.MORE_MINUTES) },
                    PillAction("Done") { app.goHome() },
                ),
            )
        }
    }

    private fun post(delayMs: Long, block: () -> Unit) {
        lateinit var runnable: Runnable
        runnable = Runnable {
            pending.remove(runnable)
            block()
        }
        pending += runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun cancelAll() {
        pending.forEach(handler::removeCallbacks)
        pending.clear()
    }

    private fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
