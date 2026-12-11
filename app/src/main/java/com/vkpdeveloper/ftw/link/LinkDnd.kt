package com.vkpdeveloper.ftw.link

import android.app.NotificationManager
import android.content.Context
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.notifications.DndHiding

/**
 * What computers do while the phone is on Do Not Disturb, from the two
 * switches in Settings > Computers > Notifications.
 *
 * - Sync Do Not Disturb (on by default, and all computers did before it
 *   existed): the computer goes quiet too. It still lists what comes in, but
 *   shows no banners.
 * - With sync off, Show during Do Not Disturb sends computers what DND
 *   silences, even what "Hide notifications during Do Not Disturb" takes off
 *   the phone, and they show it as usual. Without it, what DND silences
 *   stays quiet on computers as well, and only what DND lets through shows.
 *
 * The phone tells computers both switches in `device.status`; each
 * `notif.posted` says whether DND silenced it.
 */
object LinkDnd {

    /** Computers get what DND silences even when the phone hides it, and show it. */
    fun showsThrough(dndOn: Boolean, sync: Boolean, show: Boolean): Boolean = dndOn && !sync && show

    /** Show during Do Not Disturb counts only while sync is off. */
    fun showDuring(sync: Boolean, show: Boolean): Boolean = !sync && show

    fun dndOn(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return DndHiding.dndOn(nm.currentInterruptionFilter)
    }

    fun showsThrough(context: Context): Boolean {
        val prefs = Prefs(context)
        return showsThrough(dndOn(context), prefs.companionDndSync, prefs.companionNotifyDuringDnd)
    }
}
