package com.vkpdeveloper.ftw.nowplaying

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAppRuleTest {
    private fun facts(
        browser: Boolean = false,
        video: Boolean = false,
        audio: Boolean = false,
        mediaBrowser: Boolean = false,
    ) = PackageFacts(browser, video, audio, mediaBrowser)

    @Test
    fun `apps with a media browser service or audio category are music apps`() {
        assertTrue(MusicAppRule.isMusicApp("com.example.player", facts(mediaBrowser = true)))
        assertTrue(MusicAppRule.isMusicApp("com.example.player", facts(audio = true)))
    }

    @Test
    fun `browsers never count even with a media browser service`() {
        assertFalse(MusicAppRule.isMusicApp("com.example.player", facts(browser = true, mediaBrowser = true, audio = true)))
    }

    @Test
    fun `video apps never count even with a media browser service`() {
        assertFalse(MusicAppRule.isMusicApp("com.example.player", facts(video = true, mediaBrowser = true)))
    }

    @Test
    fun `apps with no audio signal do not count`() {
        assertFalse(MusicAppRule.isMusicApp("com.example.player", facts()))
    }

    @Test
    fun `YouTube video does not count even though it exports a media browser`() {
        assertFalse(MusicAppRule.isMusicApp("com.google.android.youtube", facts(mediaBrowser = true)))
        assertTrue(MusicAppRule.isMusicApp("com.google.android.apps.youtube.music", facts(audio = true, mediaBrowser = true)))
    }
}
