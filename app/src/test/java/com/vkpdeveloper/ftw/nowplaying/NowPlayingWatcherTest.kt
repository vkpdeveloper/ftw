package com.vkpdeveloper.ftw.nowplaying

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Which of a player's updates reach [NowPlayingWatcher]'s listener. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NowPlayingWatcherTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val player = MediaController(context, MediaSession(context, "player").sessionToken)
    private val heard = mutableListOf<List<NowPlayingSession>>()
    private val watcher = NowPlayingWatcher(context) { heard.add(it) }
    private val session get() = heard.last().single()

    @Before
    fun setUp() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = PLAYER
            applicationInfo = ApplicationInfo().apply {
                packageName = PLAYER
                category = ApplicationInfo.CATEGORY_AUDIO
            }
        })
        shadowOf(player).setPackageName(PLAYER)
        shadowOf(player).setPlaybackState(state(PlaybackState.STATE_PLAYING))
        shadowOf(player).setMetadata(song("Song"))
        shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(player)
        watcher.start()
        // What kind of app the player is gets read on a real thread first.
        val end = System.currentTimeMillis() + 10_000
        while (heard.isEmpty()) {
            check(System.currentTimeMillis() < end) { "the player was never followed" }
            idle()
            Thread.sleep(5)
        }
    }

    @After
    fun tearDown() = watcher.stop()

    @Test
    fun `only an update that changes what is shown is passed on`() {
        send(state(PlaybackState.STATE_PLAYING, position = 60_000))
        send(song("Song"))
        assertEquals(1, heard.size)

        send(song("Next song"))
        assertEquals(2, heard.size)
        assertEquals("Next song", session.track?.title)
    }

    @Test
    fun `a cover that comes after its title is passed on`() {
        assertFalse(session.hasArt)
        send(song("Song", cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)))
        assertEquals(2, heard.size)
        assertTrue(session.hasArt)
    }

    @Test
    fun `a pause counts from its first update and is passed on again once its time is up`() {
        send(state(PlaybackState.STATE_PAUSED))
        val pausedAt = session.track?.pausedAt
        assertNotNull(pausedAt)

        pass(1_000)
        send(state(PlaybackState.STATE_PAUSED))
        assertEquals(2, heard.size)

        pass(NowPlayingRule.HIDE_AFTER_PAUSE_MS)
        send(state(PlaybackState.STATE_PAUSED))
        send(state(PlaybackState.STATE_PAUSED))
        assertEquals(3, heard.size)
        assertEquals(pausedAt, session.track?.pausedAt)
    }

    @Test
    fun `no metadata or an ended session leaves nothing to show`() {
        send(null)
        assertNull(session.track)
        send(song("Song"))
        assertEquals("Song", session.track?.title)
        shadowOf(player).executeOnSessionDestroyed()
        idle()
        assertNull(session.track)
    }

    private fun send(state: PlaybackState) {
        shadowOf(player).executeOnPlaybackStateChanged(state)
        idle()
    }

    private fun send(metadata: MediaMetadata?) {
        shadowOf(player).executeOnMetadataChanged(metadata)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun state(state: Int, position: Long = 0) = PlaybackState.Builder().setState(state, position, 1f).build()

    /** Players that are still loading a cover often send it as null. */
    private fun song(title: String, cover: Bitmap? = null) = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
        .build()

    private companion object {
        const val PLAYER = "com.example.player"
    }
}
