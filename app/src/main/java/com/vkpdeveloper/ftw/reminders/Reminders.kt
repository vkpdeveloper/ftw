package com.vkpdeveloper.ftw.reminders

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.vkpdeveloper.ftw.profiles.ProfileGeofences
import com.vkpdeveloper.ftw.profiles.ProfileRule
import com.vkpdeveloper.ftw.profiles.ProfileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/** Where a reminder fires: arriving at or leaving a saved place. */
data class ReminderPlace(val lat: Double, val lng: Double, val radius: Int, val label: String, val leaving: Boolean) {
    /** "When you leave Office", "When you get home". */
    val phrase: String
        get() {
            val name = if (label.equals("home", ignoreCase = true)) "home" else label
            return if (leaving) "When you leave $name" else if (name == "home") "When you get home" else "When you reach $name"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("lat", lat).put("lng", lng).put("radius", radius).put("label", label).put("leaving", leaving)

    companion object {
        fun fromJson(json: JSONObject?) = json?.let {
            ReminderPlace(it.getDouble("lat"), it.getDouble("lng"), it.optInt("radius", 150), it.optString("label"), it.optBoolean("leaving"))
        }
    }
}

/**
 * Something to bring back later (N74, N38): at a time, give or take a few
 * minutes, or on arriving at or leaving a place. [pkg] opens the app it came
 * from; [taskId] ticks that task off on Done.
 */
data class Reminder(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String = "",
    val pkg: String? = null,
    val at: Long? = null,
    val place: ReminderPlace? = null,
    val taskId: String? = null,
    val taskDate: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("detail", detail)
        .put("pkg", pkg ?: JSONObject.NULL)
        .put("at", at ?: JSONObject.NULL)
        .put("place", place?.toJson() ?: JSONObject.NULL)
        .put("taskId", taskId ?: JSONObject.NULL)
        .put("taskDate", taskDate ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject) = Reminder(
            id = json.getString("id"),
            title = json.optString("title"),
            detail = json.optString("detail"),
            pkg = json.optString("pkg").takeIf { it.isNotBlank() && !json.isNull("pkg") },
            at = json.optLong("at").takeIf { !json.isNull("at") && it > 0 },
            place = ReminderPlace.fromJson(json.optJSONObject("place")),
            taskId = json.optString("taskId").takeIf { it.isNotBlank() && !json.isNull("taskId") },
            taskDate = json.optString("taskDate").takeIf { it.isNotBlank() && !json.isNull("taskDate") },
        )
    }
}

/** "When you leave Office" for a task reminded by place, else null. */
fun List<Reminder>.placeLabel(taskId: String): String? = firstOrNull { it.taskId == taskId }?.place?.phrase

/**
 * Pending reminders and their triggers. FTW never asks for exact alarms, so
 * times use an inexact window ("around 9 pm"); places use their own
 * geofences, apart from the profile ones.
 */
object Reminders {
    private val mutable = MutableStateFlow<List<Reminder>>(emptyList())
    val all: StateFlow<List<Reminder>> = mutable.asStateFlow()
    @Volatile private var loaded = false

    fun list(context: Context): List<Reminder> {
        if (!loaded) {
            val raw = prefs(context).getString(KEY, null)
            mutable.value = runCatching {
                val array = JSONArray(raw ?: "[]")
                (0 until array.length()).map { Reminder.fromJson(array.getJSONObject(it)) }
            }.getOrDefault(emptyList())
            loaded = true
        }
        return mutable.value
    }

    fun add(context: Context, reminder: Reminder): Reminder {
        save(context, list(context).filter { it.id != reminder.id } + reminder)
        arm(context, reminder)
        return reminder
    }

    fun remove(context: Context, id: String) {
        val reminder = list(context).firstOrNull { it.id == id } ?: return
        disarm(context, reminder)
        save(context, list(context).filter { it.id != id })
    }

    fun byId(context: Context, id: String) = list(context).firstOrNull { it.id == id }

    /** The reminder on a task, for its when-label. */
    fun forTask(context: Context, taskId: String) = list(context).firstOrNull { it.taskId == taskId }

    /** After a reboot alarms and geofences are gone; past times fire now. */
    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        // Fired ones stay only while their notification can still say Done.
        save(context, list(context).filter { it.at != null || it.place != null })
        list(context).forEach { reminder ->
            if (reminder.at != null && reminder.at <= now) ReminderNotifier.fire(context, reminder.id)
            else arm(context, reminder)
        }
    }

    /** Saved places a reminder can use: profile places FTW already watches for. */
    fun places(context: Context): List<ProfileRule.Place> {
        if (!ProfileGeofences.canWatch(context)) return emptyList()
        return ProfileStore.snapshot(context).profiles
            .flatMap { it.switchWhen }
            .filterIsInstance<ProfileRule.Place>()
            .filter { it.label.isNotBlank() }
            .distinctBy { it.label.lowercase() }
    }

    /** "home" finds Home; "work" and "office" find either. */
    fun placeFor(context: Context, asked: String): ProfileRule.Place? = pickPlace(places(context), asked)

    internal fun pickPlace(places: List<ProfileRule.Place>, asked: String): ProfileRule.Place? {
        val word = asked.lowercase().removePrefix("the ").trim()
        val names = if (word == "work" || word == "office") setOf("work", "office") else setOf(word)
        return places.firstOrNull { it.label.lowercase() in names }
            ?: places.firstOrNull { place -> names.any { it in place.label.lowercase() } }
    }

    /** Next "around" times for the Later choices, never in the past. */
    fun tonight(now: Long = System.currentTimeMillis()) = nextAt(now, 21, 0)

    fun tomorrowMorning(now: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 8); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    internal fun nextAt(now: Long, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun arm(context: Context, reminder: Reminder) {
        reminder.at?.let { at ->
            val alarms = context.getSystemService(AlarmManager::class.java)
            alarms.setWindow(AlarmManager.RTC_WAKEUP, at, WINDOW_MS, firePending(context, reminder.id))
        }
        reminder.place?.let { watch(context, reminder.id, it) }
    }

    private fun disarm(context: Context, reminder: Reminder) {
        if (reminder.at != null) context.getSystemService(AlarmManager::class.java).cancel(firePending(context, reminder.id))
        if (reminder.place != null) {
            runCatching { LocationServices.getGeofencingClient(context).removeGeofences(listOf(GEOFENCE_PREFIX + reminder.id)) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun watch(context: Context, id: String, place: ReminderPlace) {
        if (!ProfileGeofences.canWatch(context)) return
        val fence = Geofence.Builder()
            .setRequestId(GEOFENCE_PREFIX + id)
            .setCircularRegion(place.lat, place.lng, place.radius.coerceAtLeast(100).toFloat())
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(if (place.leaving) Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER)
            .build()
        // No initial trigger: "when I get home" said at home waits for the next arrival.
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        runCatching { LocationServices.getGeofencingClient(context).addGeofences(request, placePending(context)) }
    }

    private fun firePending(context: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.ACTION_FIRE)
            .setData(Uri.parse("ftw-reminder://$id"))
            .putExtra(ReminderReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun placePending(context: Context): PendingIntent {
        // Mutable: Play services fills in the geofencing event.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(
            context,
            PLACE_REQUEST,
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_PLACE),
            flags,
        )
    }

    private fun save(context: Context, items: List<Reminder>) {
        mutable.value = items
        prefs(context).edit().putString(KEY, JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    const val GEOFENCE_PREFIX = "reminder:"
    private const val PREFS = "ftw_reminders"
    private const val KEY = "items"
    private const val PLACE_REQUEST = 7301
    /** "Around" a time: Android may fire any time in the next ten minutes. */
    private const val WINDOW_MS = 10 * 60 * 1000L
}
