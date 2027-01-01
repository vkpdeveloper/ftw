package com.vkpdeveloper.ftw.link

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.nowplaying.NowPlayingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkMediaTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val player = MediaController(context, MediaSession(context, "player").sessionToken)

    @Test
    fun `a cover that comes after its title is used, and only for that title`() {
        assertNull(LinkMedia.art("Song", playing("Song", cover = null)))

        val withCover = playing("Song", cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        assertNull("the player already moved on", LinkMedia.art("Song before", withCover))
        val art = LinkMedia.art("Song", withCover)
        assertNotNull(art)

        assertEquals(art, LinkMedia.art("Song", playing("Song", cover = null)))
        assertNull(LinkMedia.art("Next song", playing("Next song", cover = null)))
    }

    private fun playing(title: String, cover: Bitmap?): NowPlayingSession {
        shadowOf(player).setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
                .build(),
        )
        return NowPlayingSession(player, track = null, duration = 0L, hasArt = cover != null)
    }
}
