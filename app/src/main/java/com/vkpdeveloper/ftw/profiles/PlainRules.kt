package com.vkpdeveloper.ftw.profiles

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONObject

/**
 * Rules in plain words (N72). The model only translates one sentence into
 * the rules profiles already have: a "Switch when" entry, plus Do Not
 * Disturb and ringer on the profile it switches to. Saved rules run through
 * [ProfileAuto] like hand-made ones, with no model at run time. Anything
 * else the sentence asks for is named in [Draft.skipped], never dropped
 * silently.
 */
object PlainRules {
    data class Draft(
        val profileName: String,
        /** Null when the sentence names a profile that doesn't exist yet. */
        val profileId: String?,
        val rule: ProfileRule,
        val dnd: Boolean?,
        val ringer: String?,
        val skipped: List<String>,
    )

    sealed interface Result {
        data class Made(val draft: Draft) : Result
        data class Failed(val message: String) : Result
    }

    data class Device(val address: String, val name: String)

    suspend fun draft(context: Context, sentence: String): Result {
        val ai = QuickAi(context, AiSurface.SETUP)
        ai.unavailable()?.let { return Result.Failed(it) }
        val profiles = ProfileStore.snapshot(context).profiles
        val devices = bonded(context)
        val places = places(profiles)
        val known = buildString {
            append("Profiles: ${profiles.joinToString { it.name }}.")
            if (devices.isNotEmpty()) append(" Paired Bluetooth: ${devices.joinToString { it.name }}.")
            if (places.isNotEmpty()) append(" Saved places: ${places.joinToString { it.label }}.")
        }
        val answer = runCatching {
            val out = StringBuilder()
            ai.ask(
                instructions = RULES,
                input = listOf(CodexInputItem.Message("user", "$known\nRule: ${sentence.take(300)}")),
                cacheKey = CACHE_KEY,
                sent = listOf("Your profile, device and place names"),
            ).collect { if (it is QuickEvent.Text) out.append(it.delta) }
            out.toString()
        }.getOrElse { return Result.Failed("Couldn't make that rule right now.") }
        return parse(answer, profiles, devices, places)
    }

    internal fun parse(answer: String, profiles: List<Profile>, devices: List<Device>, places: List<ProfileRule.Place>): Result {
        val json = runCatching { JSONObject(answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)) }
            .getOrElse { return Result.Failed("Couldn't read that as a rule. Try \"when I connect to my car, switch to Drive\".") }
        val name = json.optString("profile").trim().take(Profile.MAX_NAME)
        if (name.isEmpty() || name.equals(Profile.PERSONAL_NAME, ignoreCase = true)) {
            return Result.Failed("Say which profile to switch to, other than Personal.")
        }
        val skipped = json.optJSONArray("skipped")?.let { a -> List(a.length()) { a.optString(it).trim() } }.orEmpty().filter { it.isNotEmpty() }
        val whenJson = json.optJSONObject("when") ?: return Result.Failed("Say when it should happen.")
        val rule = when (whenJson.optString("type")) {
            "bluetooth" -> {
                val wanted = whenJson.optString("name").trim()
                val device = devices.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                    ?: devices.firstOrNull { wanted.isNotEmpty() && it.name.contains(wanted, ignoreCase = true) }
                    ?: return Result.Failed("No paired device called \"$wanted\". Add it on the profile page instead.")
                ProfileRule.Bluetooth(device.address, device.name)
            }
            "place" -> {
                val wanted = whenJson.optString("label").trim()
                places.firstOrNull { it.label.equals(wanted, ignoreCase = true) }
                    ?: return Result.Failed("No saved place called \"$wanted\". Add it on the profile page first.")
            }
            else -> ProfileRule.fromJson(whenJson) ?: return Result.Failed("Say when it should happen.")
        }
        val profile = profiles.firstOrNull { it.name.equals(name, ignoreCase = true) }
        return Result.Made(
            Draft(
                profileName = profile?.name ?: name,
                profileId = profile?.id,
                rule = rule,
                dnd = if (json.isNull("dnd") || !json.has("dnd")) null else json.optBoolean("dnd"),
                ringer = json.optString("ringer").takeIf { it in Profile.RINGERS },
                skipped = skipped,
            ),
        )
    }

    /** Adds the rule to its profile (creating it if needed) and returns the profile's id. */
    fun save(context: Context, draft: Draft): String {
        val profile = draft.profileId?.let { ProfileStore.find(context, it) }
            ?: ProfileStore.create(context, ProfileStarter.BLANK, draft.profileName)
        val dnd = when (draft.dnd) {
            true -> profile.dnd ?: Dnd()
            false -> null
            null -> profile.dnd
        }
        ProfileStore.update(
            context,
            profile.copy(
                switchWhen = (profile.switchWhen + draft.rule).distinct(),
                dnd = dnd,
                ringer = draft.ringer ?: profile.ringer,
            ),
        )
        return profile.id
    }

    private fun places(profiles: List<Profile>): List<ProfileRule.Place> =
        profiles.flatMap { it.switchWhen }.filterIsInstance<ProfileRule.Place>().filter { it.label.isNotBlank() }.distinctBy { it.label }

    private fun bonded(context: Context): List<Device> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        return runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bondedDevices.orEmpty()
                .map { Device(it.address, it.name ?: it.address) }
        }.getOrDefault(emptyList())
    }

    const val CACHE_KEY = "ftw-plain-rule"

    private val RULES = """
        Turn the user's rule into JSON for a phone's profiles, nothing else. Shape:
        {"profile": name, "when": W, "dnd": true|false|null, "ringer": "ring"|"vibrate"|"silent"|null, "skipped": [parts you can't do]}
        W is one of: {"type":"bluetooth","name": a paired device name from the list}, {"type":"wifi","ssid": name},
        {"type":"time","days":[1-7, Monday is 1],"from":"HH:mm","to":"HH:mm"}, {"type":"headphones"}, {"type":"place","label": a saved place from the list}.
        The profile can be new. The only actions are switching profile, Do Not Disturb and ringer: list anything else
        (texting people, playing music, opening apps) in skipped, in a few plain words each.
    """.trimIndent()
}
