package com.vkpdeveloper.ftw.profiles

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One manual profile switch, with what the phone looked like then. */
data class ManualSwitch(
    val from: String,
    val to: String,
    val weekday: Int,
    val minute: Int,
    val ssid: String?,
    val bluetooth: Set<String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("from", from).put("to", to).put("weekday", weekday).put("minute", minute)
        .put("ssid", ssid ?: "").put("bluetooth", JSONArray(bluetooth.toList()))

    companion object {
        fun fromJson(json: JSONObject) = ManualSwitch(
            from = json.optString("from"),
            to = json.optString("to"),
            weekday = json.optInt("weekday"),
            minute = json.optInt("minute"),
            ssid = json.optString("ssid").ifBlank { null },
            bluetooth = json.optJSONArray("bluetooth")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
        )
    }
}

/** A rule the user keeps applying by hand. [key] is remembered once asked, so it's offered once. */
data class ProfileHint(val profileId: String, val rule: ProfileRule, val why: String) {
    val key: String get() = "$profileId|${rule.toJson()}"
}

/** Pure pattern finding over the switch log. */
object ProfileHintRules {
    const val MIN_TIMES = 3
    private const val NEAR_MIN = 30

    fun suggest(log: List<ManualSwitch>, now: ManualSwitch, existing: List<ProfileRule>, asked: Set<String>, profileName: String): ProfileHint? {
        val to = log.filter { it.to == now.to }
        val candidates = buildList {
            now.ssid?.let { ssid ->
                if (to.count { it.ssid == ssid } >= MIN_TIMES) add(ProfileHint(now.to, ProfileRule.Wifi(ssid), "You switched to $profileName on $ssid Wi-Fi ${to.count { it.ssid == ssid }} times."))
            }
            now.bluetooth.forEach { address ->
                val times = to.count { address in it.bluetooth }
                if (times >= MIN_TIMES) add(ProfileHint(now.to, ProfileRule.Bluetooth(address, address), "You switched to $profileName with the same Bluetooth device $times times."))
            }
            timeRule(log, now)?.let { (rule, times) ->
                add(ProfileHint(now.to, rule, "You switched to $profileName around ${clock(rule.from)} on $times ${if (weekend(now.weekday)) "weekend days" else "weekdays"}."))
            }
        }
        return candidates.firstOrNull { hint -> hint.rule !in existing && hint.key !in asked }
    }

    /** Same kind of day, within half an hour, on 3+ days; the end comes from when they switched away. */
    private fun timeRule(log: List<ManualSwitch>, now: ManualSwitch): Pair<ProfileRule.Time, Int>? {
        val weekend = weekend(now.weekday)
        val into = log.filter { it.to == now.to && weekend(it.weekday) == weekend && near(it.minute, now.minute) }
        if (into.size < MIN_TIMES) return null
        val out = log.filter { it.from == now.to && weekend(it.weekday) == weekend && it.minute > now.minute }
        if (out.size < 2) return null
        val start = into.minOf { it.minute } / 15 * 15
        val end = out.map { it.minute }.sorted()[out.size / 2].let { (it + 14) / 15 * 15 }.coerceAtMost(23 * 60 + 45)
        if (end <= start) return null
        val days = if (weekend) setOf(6, 7) else setOf(1, 2, 3, 4, 5)
        return ProfileRule.Time(days, hhmm(start), hhmm(end)) to into.size
    }

    private fun near(a: Int, b: Int) = kotlin.math.abs(a - b) <= NEAR_MIN
    private fun weekend(isoDay: Int) = isoDay >= 6
    private fun hhmm(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
    private fun clock(time: String): String {
        val m = ProfileRules.minutes(time)
        val h = (m / 60) % 12
        val hour = if (h == 0) 12 else h
        val suffix = if (m / 60 < 12) "am" else "pm"
        return if (m % 60 == 0) "$hour $suffix" else "$hour:%02d $suffix".format(m % 60)
    }
}

/**
 * N50: logs manual switches and, the next time a switch fits a pattern,
 * offers once to make it a rule. AI on and Profile suggestions on only.
 */
object ProfileHints {
    private const val FILE = "profile_hints"
    private const val LOG = "log"
    private const val ASKED = "asked"
    private const val MAX_LOG = 60

    private val pendingFlow = MutableStateFlow<ProfileHint?>(null)
    val pending: StateFlow<ProfileHint?> = pendingFlow

    fun onManualSwitch(context: Context, from: String, to: String, c: RuleConditions) {
        if (from == to) return
        val file = file(context)
        val entry = ManualSwitch(from, to, c.weekday, c.minute, c.ssid, c.bluetooth)
        val log = (read(context) + entry).takeLast(MAX_LOG)
        file.edit { putString(LOG, JSONArray(log.map { it.toJson() }).toString()) }
        if (!AiGate.isOn(context) || !Prefs(context).lifeConfig.profileHints) return
        val profile = ProfileStore.find(context, to)?.takeIf { !it.isPersonal } ?: return
        val hint = ProfileHintRules.suggest(log, entry, profile.switchWhen, asked(context), profile.name) ?: return
        pendingFlow.value = hint.copy(rule = named(context, hint.rule))
    }

    fun accept(context: Context, hint: ProfileHint) {
        markAsked(context, hint)
        val profile = ProfileStore.find(context, hint.profileId) ?: return
        ProfileStore.update(context, profile.copy(switchWhen = profile.switchWhen + hint.rule))
        ProfileAuto.onRulesChanged(context)
    }

    fun decline(context: Context, hint: ProfileHint) = markAsked(context, hint)

    private fun markAsked(context: Context, hint: ProfileHint) {
        pendingFlow.value = null
        file(context).edit { putStringSet(ASKED, asked(context) + hint.key) }
    }

    /** A Bluetooth rule shows the device name when Android tells us. */
    private fun named(context: Context, rule: ProfileRule): ProfileRule {
        if (rule !is ProfileRule.Bluetooth) return rule
        val name = runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(rule.address)?.name
        }.getOrNull()
        return if (name.isNullOrBlank()) rule else rule.copy(name = name)
    }

    private fun read(context: Context): List<ManualSwitch> = runCatching {
        val array = JSONArray(file(context).getString(LOG, "[]"))
        (0 until array.length()).map { ManualSwitch.fromJson(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun asked(context: Context): Set<String> = file(context).getStringSet(ASKED, emptySet()).orEmpty()

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

/** Home shows the offer right after the switch that fits. */
@Composable
fun ProfileHintSheet() {
    val context = LocalContext.current
    val hint by ProfileHints.pending.collectAsState()
    val current = hint ?: return
    FtwSheet(onDismiss = { ProfileHints.decline(context, current) }, title = "Make it automatic?") {
        SheetText(current.why)
        SheetAction("Make it automatic", onClick = { ProfileHints.accept(context, current) })
        SheetAction("No", onClick = { ProfileHints.decline(context, current) })
    }
}
