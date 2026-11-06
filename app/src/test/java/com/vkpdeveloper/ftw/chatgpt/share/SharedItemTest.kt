package com.vkpdeveloper.ftw.chatgpt.share

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a share from another app turns into (N21, C18). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharedItemTest {

    @Test
    fun `a shared page is a link titled by the subject the app sent`() {
        val item = SharedItem.from("text/plain", "https://www.example.com/rice?x=1", "How to cook perfect rice", emptyList())
        assertEquals(SharedItem.Link("https://www.example.com/rice?x=1", "How to cook perfect rice"), item)
    }

    @Test
    fun `a short caption around a link is its title, long text stays text`() {
        val captioned = SharedItem.from("text/plain", "Check this out: https://youtu.be/abc.", null, emptyList())
        assertEquals(SharedItem.Link("https://youtu.be/abc", "Check this out"), captioned)

        val article = "A".repeat(400) + " https://example.com/source"
        assertTrue(SharedItem.from("text/plain", article, null, emptyList()) is SharedItem.Text)
    }

    @Test
    fun `photos win over their caption and nothing usable is null`() {
        val photos = (1..6).map { Uri.parse("content://media/photo/$it") }
        val item = SharedItem.from("image/jpeg", "caption", null, photos)
        assertEquals(SharedItem.Photos(photos.take(SharedItem.MAX_PHOTOS)), item)

        assertNull(SharedItem.from("text/plain", "   ", null, emptyList()))
        assertNull(SharedItem.from("image/png", null, null, emptyList()))
    }

    @Test
    fun `continue in chat carries the link, the question and the answer`() {
        val link = SharedItem.Link("https://example.com/rice", "Perfect rice")
        val prompt = SharePrompts.chat(link, ShareAsk.SUMMARISE, null, "Rinse, soak, 1:1.5 water.")
        assertTrue(prompt.startsWith("About this link I shared: Perfect rice\nhttps://example.com/rice"))
        assertTrue("You summarised it as: Rinse, soak, 1:1.5 water." in prompt)

        val asked = SharePrompts.chat(link, null, "Is this for basmati?", null)
        assertTrue(asked.endsWith("I asked: Is this for basmati?"))
        assertEquals("Perfect rice", SharePrompts.task(link))
        assertEquals("https://example.com/x", SharePrompts.task(SharedItem.Link("https://example.com/x", null)))
    }

    @Test
    fun `photos shrink to the long side limit and keep their shape`() {
        assertEquals(1536 to 1152, SharedPhotos.fitted(4000, 3000))
        assertEquals(800 to 600, SharedPhotos.fitted(800, 600))
        assertEquals(2, SharedPhotos.sampleSize(4000, 3000))
        assertEquals(1, SharedPhotos.sampleSize(2000, 1000))
    }

    @Test
    fun `a big shared photo goes out as a shrunk jpeg data url`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val file = File(app.cacheDir, "big.png")
        file.outputStream().use { Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }

        val urls = SharedPhotos.dataUrls(app.contentResolver, listOf(Uri.fromFile(file), Uri.fromFile(File(app.cacheDir, "missing.png"))))

        assertEquals(1, urls.size)
        assertTrue(urls[0].startsWith("data:image/jpeg;base64,"))
        val bytes = Base64.decode(urls[0].substringAfter(","), Base64.DEFAULT)
        val sent = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(1536 to 1024, sent.width to sent.height)
    }
}
