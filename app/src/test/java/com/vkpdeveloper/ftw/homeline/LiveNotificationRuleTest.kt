package com.vkpdeveloper.ftw.homeline

import android.app.Application
import android.app.Notification
import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LiveNotificationRuleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun builder(title: String = "Your ride", text: String = "Driver is 3 min away") =
        Notification.Builder(context, "c")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)

    private fun kind(n: Notification, pkg: String = "com.ride.app") = LiveNotificationRule.kindOf(n, pkg, OWN)

    @Test
    fun `a notification asking to be a Live Update is live`() {
        val n = builder().setOngoing(true).addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) }).build()
        assertEquals(HomeLineKind.LIVE, kind(n))
    }

    @Test
    fun `a progress style with stage points is a ride or order, without them it is live`() {
        val trip = builder().setStyle(
            Notification.ProgressStyle()
                .setProgress(40)
                .setProgressPoints(listOf(Notification.ProgressStyle.Point(50))),
        ).build()
        val plain = builder(title = "Uploading").setStyle(Notification.ProgressStyle().setProgress(40)).build()

        assertEquals(HomeLineKind.ORDER, kind(trip))
        assertEquals(HomeLineKind.LIVE, kind(plain))
    }

    @Test
    fun `ongoing navigation is a ride, ongoing progress with an end is live with a percent`() {
        val nav = builder().setOngoing(true).setCategory(Notification.CATEGORY_NAVIGATION).build()
        val upload = builder(title = "Uploading", text = "photo.jpg").setOngoing(true).setProgress(200, 50, false).build()

        assertEquals(HomeLineKind.ORDER, kind(nav))
        assertEquals(HomeLineKind.LIVE, kind(upload))
        assertEquals(25, LiveNotificationRule.percent(upload))
    }

    @Test
    fun `plain foreground service noise, media, calls and transport controls never show`() {
        val syncing = builder(title = "Syncing", text = "").setOngoing(true).setProgress(0, 0, true).build()
        val service = builder(title = "VPN on").setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).build()
        val media = builder(title = "Song").setOngoing(true).setCategory(Notification.CATEGORY_PROGRESS)
            .setStyle(Notification.MediaStyle()).build()
        val transport = builder(title = "Song").setOngoing(true).setCategory(Notification.CATEGORY_TRANSPORT).build()
        val call = builder(title = "Mum").setOngoing(true).setCategory(Notification.CATEGORY_CALL)
            .addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) }).build()

        listOf(syncing, service, media, transport, call).forEach { assertNull(kind(it)) }
    }

    @Test
    fun `not ongoing, untitled, group summaries, the system and FTW itself never show`() {
        val oneOff = builder().setCategory(Notification.CATEGORY_NAVIGATION).build()
        val untitled = builder(title = "").setOngoing(true).setCategory(Notification.CATEGORY_NAVIGATION).build()
        val summary = builder().setOngoing(true).setCategory(Notification.CATEGORY_NAVIGATION)
            .setGroup("g").setGroupSummary(true).build()
        val nav = builder().setOngoing(true).setCategory(Notification.CATEGORY_NAVIGATION).build()

        assertNull(kind(oneOff))
        assertNull(kind(untitled))
        assertNull(kind(summary))
        assertNull(kind(nav, pkg = OWN))
        assertNull(kind(nav, pkg = "com.android.systemui"))
    }

    @Test
    fun `status leads with the Live Update chip text unless the rest already says it`() {
        val withChip = builder(title = "Order on the way", text = "Rider picked it up").setShortCriticalText("8 min").build()
        val repeated = builder(title = "Arriving in 8 min", text = "Rider picked it up").setShortCriticalText("8 min").build()

        assertEquals("8 min  ·  Rider picked it up", LiveNotificationRule.status(withChip))
        assertEquals("Rider picked it up", LiveNotificationRule.status(repeated))
    }

    private companion object {
        const val OWN = "com.vkpdeveloper.ftw"
    }
}
