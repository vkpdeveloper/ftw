package com.vkpdeveloper.ftw.profiles

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

/** Keeps one Android geofence per place rule. Needs fine plus background location. */
object ProfileGeofences {

    fun hasBackground(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun canWatch(context: Context): Boolean = ProfileAuto.hasLocation(context) && hasBackground(context)

    @SuppressLint("MissingPermission")
    fun sync(context: Context) {
        val app = context.applicationContext
        val places = ProfileStore.snapshot(app).profiles
            .flatMap { it.switchWhen }
            .filterIsInstance<ProfileRule.Place>()
            .distinctBy(ProfileRules::placeKey)
        // Without place rules, and with none ever added, there is nothing to
        // remove: skip binding Play services at all.
        val state = app.getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE)
        if (places.isEmpty() && !state.getBoolean(ADDED, true)) return
        val client = LocationServices.getGeofencingClient(app)
        val intent = pendingIntent(app)
        client.removeGeofences(intent).addOnCompleteListener {
            if (places.isEmpty() || !canWatch(app)) {
                state.edit { putBoolean(ADDED, false) }
                return@addOnCompleteListener
            }
            state.edit { putBoolean(ADDED, true) }
            val request = GeofencingRequest.Builder()
                .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
                .addGeofences(
                    places.map { place ->
                        Geofence.Builder()
                            .setRequestId(ProfileRules.placeKey(place))
                            .setCircularRegion(place.lat, place.lng, place.radius.toFloat())
                            .setExpirationDuration(Geofence.NEVER_EXPIRE)
                            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                            .build()
                    },
                )
                .build()
            runCatching {
                client.addGeofences(request, intent)
                    .addOnFailureListener { Log.w(TAG, "Place rules not watched", it) }
            }
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        // Mutable: Play services fills in the geofencing event.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, 0, Intent(context, ProfileGeofenceReceiver::class.java), flags)
    }

    private const val TAG = "ProfileGeofences"
    private const val STATE_FILE = "profile_auto"

    /** Whether geofences may be registered. Unknown on old installs, so it starts true. */
    private const val ADDED = "geofences_added"
}
