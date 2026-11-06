package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.briefs.EveningWrapWorker
import com.vkpdeveloper.ftw.calls.CallerRoleActivity
import com.vkpdeveloper.ftw.config.LifeConfig
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.HealthPermissionActivity
import com.vkpdeveloper.ftw.homeline.HomeLineKind
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeRequests
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeTarget

/** Settings > AI rows for home line and briefs. Hidden with AI off, like everything AI. */
@Composable
fun LifeAiRows(prefs: Prefs) {
    val context = LocalContext.current
    if (!AiGate.isOn(context)) return
    val life = prefs.lifeConfig
    val on = HomeLineKind.entries.count { it.id !in life.homeLineOff }
    SettingsCard {
        NavRow("Home line", value = if (on == 0) "Off" else "$on of ${HomeLineKind.entries.size}") {
            HomeRequests.show(HomeTarget.Settings(SettingsPane.HOME_LINE))
        }
        NavRow("Briefs", value = briefsValue(life)) { HomeRequests.show(HomeTarget.Settings(SettingsPane.BRIEFS)) }
    }
}

private fun briefsValue(life: LifeConfig): String {
    val count = listOf(life.morningBrief, life.eveningWrap, life.weeklyReview).count { it }
    return if (count == 0) "Off" else "$count on"
}

/** What each kind needs from Android; asked when the user turns that kind on. */
private fun HomeLineKind.needs(): Pair<PermissionStatus.Capability, String>? = when (this) {
    HomeLineKind.EVENT -> PermissionStatus.Capability.CALENDAR to "To show your next event above the dock. Nothing leaves your phone."
    HomeLineKind.ORDER, HomeLineKind.CALL ->
        PermissionStatus.Capability.NOTIFICATION_LISTENER to "To read order, ride and missed-call notifications while they show."
    HomeLineKind.BILL -> PermissionStatus.Capability.SMS to "To find bills due in your bank texts."
    HomeLineKind.SPEND, HomeLineKind.WEEK -> null
}

@Composable
fun HomeLinePage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    var off by remember { mutableStateOf(prefs.lifeConfig.homeLineOff) }
    SettingsPage(title = "Home line", onBack = onBack) {
        SettingsNote("At most one line above the dock. Long-press it for Not now.")
        SettingsCard {
            HomeLineKind.entries.forEach { kind ->
                val need = kind.needs()?.takeUnless { PermissionStatus.isGranted(context, prefs, it.first) }
                val on = kind.id !in off
                SwitchRow(kind.label, on, subtitle = if (on && need != null) "Needs ${need.first.label()}" else null) { checked ->
                    val life = prefs.lifeConfig
                    val next = if (checked) life.homeLineOff - kind.id else (life.homeLineOff + kind.id).distinct()
                    prefs.lifeConfig = life.copy(homeLineOff = next)
                    off = next
                    if (checked && need != null) onEnable(need.first, need.second)
                }
            }
        }
    }
}

private fun PermissionStatus.Capability.label(): String = when (this) {
    PermissionStatus.Capability.CALENDAR -> "calendar access"
    PermissionStatus.Capability.NOTIFICATION_LISTENER -> "notification access"
    PermissionStatus.Capability.SMS -> "text messages access"
    else -> "access"
}

private val MORNING_HOURS = listOf(5, 6, 7, 8, 9)
private val EVENING_HOURS = listOf(19, 20, 21, 22, 23)

private fun hourLabel(hour: Int) = when {
    hour == 0 -> "12 am"
    hour < 12 -> "$hour am"
    hour == 12 -> "12 pm"
    else -> "${hour - 12} pm"
}

@Composable
fun BriefsPage(prefs: Prefs, onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    var life by remember { mutableStateOf(prefs.lifeConfig) }
    fun save(next: LifeConfig) {
        prefs.lifeConfig = next
        life = next
    }
    SettingsPage(title = "Briefs", onBack = onBack) {
        SettingsCard {
            SwitchRow("Morning brief", life.morningBrief, subtitle = "Under the clock, on the first open of the morning") {
                save(life.copy(morningBrief = it))
            }
            if (life.morningBrief) {
                ChoiceRow(
                    title = "From",
                    options = MORNING_HOURS.map(::hourLabel),
                    selected = MORNING_HOURS.indexOf(life.morningFrom / 60).coerceAtLeast(0),
                    onSelect = { save(life.copy(morningFrom = MORNING_HOURS[it] * 60)) },
                )
                SwitchRow("Sleep", life.briefSleep, subtitle = "Only when last night was unusual") { checked ->
                    save(life.copy(briefSleep = checked))
                    if (checked) {
                        context.startActivity(
                            Intent(context, HealthPermissionActivity::class.java)
                                .putExtra(HealthPermissionActivity.EXTRA_SLEEP, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
        }
        SettingsCard {
            SwitchRow("Evening wrap-up", life.eveningWrap) { checked ->
                save(life.copy(eveningWrap = checked))
                EveningWrapWorker.sync(context)
                if (checked && !PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.POST_NOTIFICATIONS)) {
                    onEnable(PermissionStatus.Capability.POST_NOTIFICATIONS, "One notification at that time. Without it, the wrap-up shows on home.")
                }
            }
            if (life.eveningWrap) {
                ChoiceRow(
                    title = "At",
                    options = EVENING_HOURS.map(::hourLabel),
                    selected = EVENING_HOURS.indexOf(life.eveningAt / 60).coerceAtLeast(0),
                    onSelect = {
                        save(life.copy(eveningAt = EVENING_HOURS[it] * 60))
                        EveningWrapWorker.sync(context)
                    },
                )
            }
        }
        SettingsCard {
            SwitchRow("Weekly review", life.weeklyReview, subtitle = "Sunday evening, saved in your ftw folder") {
                save(life.copy(weeklyReview = it))
            }
        }
        SettingsCard {
            SwitchRow("Next app hint", life.nextAppHint, subtitle = "One app name under Essentials when it's clear") {
                save(life.copy(nextAppHint = it))
            }
            SwitchRow("Profile suggestions", life.profileHints) { save(life.copy(profileHints = it)) }
            SwitchRow("Who is calling", life.callerHints, subtitle = "A clue for unknown numbers, from your texts") { checked ->
                save(life.copy(callerHints = checked))
                if (checked) {
                    context.startActivity(Intent(context, CallerRoleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (!PermissionStatus.isGranted(context, prefs, PermissionStatus.Capability.SMS)) {
                        onEnable(PermissionStatus.Capability.SMS, "Reads recent texts for the caller's number, on your phone.")
                    }
                }
            }
        }
    }
}
