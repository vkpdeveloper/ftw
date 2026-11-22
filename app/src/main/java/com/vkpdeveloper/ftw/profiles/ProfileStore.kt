package com.vkpdeveloper.ftw.profiles

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.HomeApp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Single funnel for profiles.
 *
 * The list lives in the main Prefs file under [KEY_PROFILES], so editing it
 * mirrors into `config.json` like every other setting. Which profile is on,
 * Personal's parked home while another is on, and the manual hold are device
 * state: they live in their own Prefs file and are never backed up.
 *
 * Switching swaps the [HomeLayer] (Essentials, their count, ink) in and out of
 * the existing Prefs keys. Everything that already reads Essentials or ink,
 * saved links on home included, then follows the active profile without
 * knowing profiles exist.
 */
object ProfileStore {

    private const val KEY_PROFILES = "PROFILES"
    private const val STATE_FILE = "profile_state"
    private const val ACTIVE = "active"
    private const val PARKED = "parked"
    private const val HOLD = "hold"

    data class Snapshot(val profiles: List<Profile>, val activeId: String) {
        val active: Profile get() = profiles.firstOrNull { it.id == activeId } ?: personal
        val personal: Profile get() = profiles.firstOrNull { it.isPersonal } ?: Profile.PERSONAL
        val multiple: Boolean get() = profiles.size > 1
    }

    /** One switch, for home's name flash and the note after a rule switched. */
    data class Switch(val profileId: String, val auto: Boolean, val from: String, val at: Long)

    private val mutable = MutableStateFlow(Snapshot(listOf(Profile.PERSONAL), Profile.PERSONAL_ID))
    val state: StateFlow<Snapshot> = mutable

    private val lastSwitch = MutableStateFlow<Switch?>(null)
    val switches: StateFlow<Switch?> = lastSwitch

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val app = context.applicationContext
            val profiles = normalize(parse(mainPrefs(app).getString(KEY_PROFILES, "").orEmpty()))
            val active = stateFile(app).getString(ACTIVE, null)?.takeIf { id -> profiles.any { it.id == id } }
                ?: Profile.PERSONAL_ID
            mutable.value = Snapshot(profiles, active)
            loaded = true
        }
    }

    fun snapshot(context: Context): Snapshot {
        ensureLoaded(context)
        return mutable.value
    }

    fun active(context: Context): Profile = snapshot(context).active

    fun activeId(context: Context): String = snapshot(context).activeId

    fun find(context: Context, id: String): Profile? = snapshot(context).profiles.firstOrNull { it.id == id }

    /** Paused apps of the active profile, or null on Personal, which uses the Paused apps list. */
    fun pausedApps(context: Context): Set<String>? = active(context).takeIf { !it.isPersonal }?.pausedApps?.toSet()

    /** Habit ids the active profile shows on home, or null for the ones marked Show on home. */
    fun homeHabitIds(context: Context): List<String>? = active(context).takeIf { !it.isPersonal }?.habits

    // ── switching ────────────────────────────────────────────────────────────

    /**
     * Turns [id] on: parks or saves the outgoing home layer, loads the
     * incoming one, then applies its phone options. Returns false when [id]
     * is already on or unknown.
     */
    fun switchTo(context: Context, id: String, auto: Boolean): Boolean {
        val app = context.applicationContext
        val from: Profile
        val to: Profile
        synchronized(this) {
            val snap = snapshot(app)
            if (id == snap.activeId) return false
            to = snap.profiles.firstOrNull { it.id == id } ?: return false
            from = snap.active
            val prefs = Prefs(app)
            val live = readLive(prefs)
            var profiles = snap.profiles
            val personalLayer = if (from.isPersonal) live else parked(app) ?: live
            if (!from.isPersonal) profiles = profiles.map { if (it.id == from.id) it.withLayer(live) else it }
            // State first: the config mirror reads it to fold the live keys back correctly.
            stateFile(app).edit(commit = true) {
                putString(ACTIVE, id)
                if (to.isPersonal) remove(PARKED) else putString(PARKED, layerToJson(personalLayer).toString())
            }
            mutable.value = Snapshot(profiles, id)
            writeProfiles(app, profiles)
            writeLive(prefs, if (to.isPersonal) personalLayer else to.layer(personalLayer))
        }
        postInk(app)
        ProfileEffects.apply(app, from, to)
        lastSwitch.value = Switch(id, auto, from.id, System.currentTimeMillis())
        ProfileTile.refresh(app)
        return true
    }

    fun hold(context: Context): Set<String>? =
        stateFile(context).getString(HOLD, null)?.let { text ->
            runCatching { JSONArray(text).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }.getOrNull()
        }

    fun setHold(context: Context, hold: Set<String>?) {
        stateFile(context).edit {
            if (hold == null) remove(HOLD) else putString(HOLD, JSONArray(hold.sorted()).toString())
        }
    }

    // ── editing ──────────────────────────────────────────────────────────────

    /**
     * Makes a profile from [starter]. Its Essentials start as a copy of the
     * profile that is on now, and it goes just above Personal.
     */
    fun create(context: Context, starter: ProfileStarter, name: String): Profile {
        val app = context.applicationContext
        val live = readLive(Prefs(app))
        val profile = starter.build(
            id = "p" + UUID.randomUUID().toString().replace("-", "").take(10),
            name = name.trim().take(Profile.MAX_NAME).ifEmpty { starter.label },
            layer = live,
        )
        synchronized(this) {
            val current = snapshot(app).profiles
            val next = current.filterNot { it.isPersonal } + profile + current.filter { it.isPersonal }
            commit(app, next)
        }
        return profile
    }

    /**
     * Saves options changed on a profile's page. Essentials are edited on home,
     * so the active profile keeps its live ones; ink goes through [setInk].
     */
    fun update(context: Context, profile: Profile) {
        val app = context.applicationContext
        val before: Profile
        val isActive: Boolean
        synchronized(this) {
            val snap = snapshot(app)
            before = snap.profiles.firstOrNull { it.id == profile.id } ?: return
            isActive = snap.activeId == profile.id
            val saved = profile.copy(
                name = profile.name.trim().take(Profile.MAX_NAME).ifEmpty { before.name },
                essentials = before.essentials,
                appsNum = before.appsNum,
                ink = before.ink,
            )
            commit(app, snap.profiles.map { if (it.id == profile.id) saved else it })
        }
        // Phone options of the profile that is on take effect now.
        if (isActive) ProfileEffects.apply(app, before, active(app))
        ProfileAuto.onRulesChanged(app)
        ProfileTile.refresh(app)
    }

    fun setInk(context: Context, profileId: String, ink: FtwInk) {
        val app = context.applicationContext
        synchronized(this) {
            val snap = snapshot(app)
            when {
                profileId == snap.activeId -> FtwInkController.select(Prefs(app), ink)
                profileId == Profile.PERSONAL_ID -> parked(app)?.let { layer ->
                    stateFile(app).edit(commit = true) { putString(PARKED, layerToJson(layer.copy(ink = ink.id)).toString()) }
                    // config.json's top level is Personal: rewriting the list refolds it.
                    commit(app, snap.profiles)
                }
                else -> commit(app, snap.profiles.map { if (it.id == profileId) it.copy(ink = ink.id) else it })
            }
        }
    }

    /** The ink a profile shows, whether it is on or not. */
    fun inkOf(context: Context, profileId: String): FtwInk {
        val snap = snapshot(context)
        val id = when {
            profileId == snap.activeId -> Prefs(context).appInk
            profileId == Profile.PERSONAL_ID -> parked(context)?.ink ?: Prefs(context).appInk
            else -> snap.profiles.firstOrNull { it.id == profileId }?.ink
        }
        return FtwInk.fromId(id)
    }

    /** The Essentials a profile shows, whether it is on or not. */
    fun essentialsOf(context: Context, profileId: String): List<HomeApp> {
        val snap = snapshot(context)
        val layer = when {
            profileId == snap.activeId -> readLive(Prefs(context))
            profileId == Profile.PERSONAL_ID -> parked(context) ?: readLive(Prefs(context))
            else -> snap.profiles.firstOrNull { it.id == profileId }?.layer(readLive(Prefs(context)))
        } ?: return emptyList()
        return layer.apps.filter { it.slot <= layer.appsNum }.sortedBy { it.slot }
    }

    /** New priority order, highest first. Personal stays last whatever is passed. */
    fun reorder(context: Context, ids: List<String>) {
        val app = context.applicationContext
        synchronized(this) {
            val current = snapshot(app).profiles
            val byId = current.associateBy { it.id }
            val ordered = ids.mapNotNull { byId[it] } + current.filter { it.id !in ids }
            commit(app, normalize(ordered))
        }
        ProfileAuto.onRulesChanged(app)
    }

    /** Deletes a profile. Its tasks move to Personal; Personal itself can't be deleted. */
    suspend fun delete(context: Context, id: String) {
        val app = context.applicationContext
        if (id == Profile.PERSONAL_ID) return
        if (activeId(app) == id) {
            main.postAndWait { switchTo(app, Profile.PERSONAL_ID, auto = false) }
            setHold(app, null)
        }
        synchronized(this) {
            commit(app, snapshot(app).profiles.filterNot { it.id == id })
        }
        ProfileEffects.forget(app, id)
        com.vkpdeveloper.ftw.tasks.TasksRepository(app).moveProfileTasks(from = id, to = null)
        ProfileAuto.onRulesChanged(app)
        ProfileTile.refresh(app)
    }

    // ── config.json ──────────────────────────────────────────────────────────

    fun foldIntoConfig(context: Context, config: AppConfig): AppConfig {
        val app = context.applicationContext
        val snap = snapshot(app)
        val stored = mainPrefs(app).getString(KEY_PROFILES, "").orEmpty().takeIf { it.isNotBlank() }?.let { snap.profiles }
        return ProfileFold.toConfig(config, snap.activeId, parked(app), stored)
    }

    /**
     * Called after `config.json`'s top level was written into Prefs. That top
     * level is Personal, so when another profile is on, it is parked again and
     * the active profile's layer goes back on top.
     */
    fun applyFromConfig(context: Context, prefs: Prefs, profiles: List<Profile>?) {
        val app = context.applicationContext
        synchronized(this) {
            val snap = snapshot(app)
            val list = profiles?.let(::normalize) ?: snap.profiles
            if (profiles != null) writeProfiles(app, list)
            val active = list.firstOrNull { it.id == snap.activeId }
            if (active == null || active.isPersonal) {
                stateFile(app).edit(commit = true) { putString(ACTIVE, Profile.PERSONAL_ID).remove(PARKED) }
                mutable.value = Snapshot(list, Profile.PERSONAL_ID)
                postInk(app)
            } else {
                val personal = readLive(prefs)
                stateFile(app).edit(commit = true) { putString(PARKED, layerToJson(personal).toString()) }
                mutable.value = Snapshot(list, active.id)
                writeLive(prefs, active.layer(personal))
                postInk(app)
            }
        }
    }

    // ── internals ────────────────────────────────────────────────────────────

    private fun commit(context: Context, profiles: List<Profile>) {
        val list = normalize(profiles)
        mutable.value = Snapshot(list, mutable.value.activeId.takeIf { id -> list.any { it.id == id } } ?: Profile.PERSONAL_ID)
        writeProfiles(context, list)
    }

    private fun writeProfiles(context: Context, profiles: List<Profile>) {
        mainPrefs(context).edit { putString(KEY_PROFILES, Profile.listToJson(profiles).toString()) }
    }

    /** Personal is always present and always last. */
    fun normalize(profiles: List<Profile>): List<Profile> {
        val personal = profiles.firstOrNull { it.isPersonal } ?: Profile.PERSONAL
        return profiles.filterNot { it.isPersonal }.distinctBy { it.id } + personal
    }

    private fun parse(text: String): List<Profile> =
        if (text.isBlank()) emptyList() else runCatching { Profile.listFromJson(JSONArray(text)) }.getOrDefault(emptyList())

    private fun parked(context: Context): HomeLayer? =
        stateFile(context).getString(PARKED, null)?.let { runCatching { layerFromJson(JSONObject(it)) }.getOrNull() }

    fun readLive(prefs: Prefs): HomeLayer = HomeLayer(
        apps = (1..8).mapNotNull { slot ->
            val pkg = prefs.getAppPackage(slot)
            if (pkg.isBlank()) null
            else HomeApp(slot, prefs.getAppName(slot), pkg, prefs.getAppActivityClassName(slot), prefs.getAppUser(slot))
        },
        appsNum = prefs.homeAppsNum,
        ink = prefs.appInk,
    )

    private fun writeLive(prefs: Prefs, layer: HomeLayer) {
        val bySlot = layer.apps.associateBy { it.slot }
        for (slot in 1..8) {
            val app = bySlot[slot]
            prefs.setHomeApp(slot, app?.label.orEmpty(), app?.pkg.orEmpty(), app?.className.orEmpty(), app?.user.orEmpty())
        }
        prefs.homeAppsNum = layer.appsNum
        prefs.appInk = layer.ink
    }

    /** Ink is Compose state; reseed it on the main thread whoever switched. */
    private fun postInk(context: Context) {
        main.post { FtwInkController.init(Prefs(context)) }
    }

    private fun layerToJson(layer: HomeLayer): JSONObject = JSONObject()
        .put("apps", JSONArray().apply { layer.apps.forEach { put(it.toJson()) } })
        .put("appsNum", layer.appsNum)
        .put("ink", layer.ink)

    private fun layerFromJson(json: JSONObject): HomeLayer = HomeLayer(
        apps = json.optJSONArray("apps")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(HomeApp::fromJson) } }.orEmpty(),
        appsNum = json.optInt("appsNum", 4).coerceIn(0, 8),
        ink = json.optString("ink", FtwInk.DEFAULT.id),
    )

    private fun mainPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("com.vkpdeveloper.ftw", 0)

    private fun stateFile(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE)

    private suspend fun Handler.postAndWait(block: () -> Unit) {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        post { runCatching(block); done.complete(Unit) }
        done.await()
    }
}
