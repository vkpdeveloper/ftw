package com.vkpdeveloper.ftw.clipboard

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardHistoryTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `version 1 text history survives the move to version 2`() = runBlocking {
        val name = "clipboard_migration_test.db"
        val path = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        // Exactly what Room created for version 1.
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `clipboard_history` " +
                    "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)",
            )
            db.execSQL("INSERT INTO clipboard_history (text, timestamp) VALUES ('first', 1), ('second', 2)")
            db.version = 1
        }

        val db = Room.databaseBuilder(context, ClipboardDatabase::class.java, name)
            .addMigrations(ClipboardDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        val dao = db.clipboardDao()
        assertEquals(listOf("second", "first"), dao.observeAll().first().map { it.text })
        assertNull(dao.latest()?.image)
        dao.insert(ClipboardEntry(text = "Image 1 x 1", timestamp = 3, image = "a.png"))
        assertEquals("a.png", dao.latest()?.image)
        db.close()
    }

    @Test
    fun `an image is scaled, stored once by content and deleted with its row`() = runBlocking {
        val first = ClipImages.prepare(context, jpeg(5000, 100))!!
        assertEquals("scaled width of ${first.name}", ClipImages.MAX_EDGE, first.width)
        val name = ClipboardHistory.addImage(context, first)!!
        assertTrue("stored $name", ClipImages.file(context, name).exists())
        assertTrue("thumbnail of $name", ClipImages.thumb(context, name).exists())

        // The same pixels again: already the newest entry, so nothing new.
        val again = ClipImages.prepare(context, jpeg(5000, 100))!!
        assertEquals("same pixels, same name", name, again.name)
        assertNull("already newest", ClipboardHistory.addImage(context, again))

        // Re-reading the stored PNG keeps its bytes, so it keeps its name.
        val stored = ClipImages.tempFile(context).also { ClipImages.file(context, name).copyTo(it, overwrite = true) }
        assertEquals("re-read keeps the name", name, ClipImages.prepare(context, stored)!!.name)

        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        assertEquals("one image row", 1, dao.images().size)
        ClipboardHistory.delete(context, dao.findImage(name)!!.id)
        assertFalse("deleted $name", ClipImages.file(context, name).exists())
        assertFalse("deleted thumbnail of $name", ClipImages.thumb(context, name).exists())
    }

    @Test
    fun `a saved clip is known by its copy time until an entry is deleted or another image is added`() = runBlocking {
        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        assertFalse("nothing saved yet", ClipboardHistory.isSaved(1_000))

        val name = ClipboardHistory.addImage(context, ClipImages.prepare(context, png(30, 20))!!, clipTime = 1_000)!!
        assertTrue("saved", ClipboardHistory.isSaved(1_000))
        assertFalse("copied again on purpose", ClipboardHistory.isSaved(2_000))

        assertNull(ClipboardHistory.addImage(context, ClipImages.prepare(context, png(30, 20))!!, clipTime = 2_000))
        assertTrue("already newest counts as saved", ClipboardHistory.isSaved(2_000))

        val other = ClipboardHistory.addImage(context, ClipImages.prepare(context, png(40, 20))!!)!!
        assertFalse("another image on top", ClipboardHistory.isSaved(2_000))
        assertFalse("no copy time", ClipboardHistory.isSaved(0))

        ClipboardHistory.addImage(context, ClipImages.prepare(context, png(30, 20))!!, clipTime = 3_000)
        assertTrue("back on top", ClipboardHistory.isSaved(3_000))
        ClipboardHistory.delete(context, dao.findImage(name)!!.id)
        assertFalse("deleted", ClipboardHistory.isSaved(3_000))

        ClipboardHistory.delete(context, dao.findImage(other)!!.id)
    }

    @Test
    fun `something that is not an image is refused and cleaned up`() {
        val junk = ClipImages.tempFile(context).apply { writeText("not an image") }
        assertNull(ClipImages.prepare(context, junk))
        assertFalse(junk.exists())
    }

    @Test
    fun `a photo that fits is kept as the JPEG it is, a screenshot as the PNG it is`() = runBlocking {
        val photo = jpeg(1200, 900)
        val photoBytes = photo.readBytes()
        val kept = ClipImages.prepare(context, photo)!!
        assertTrue(kept.name.endsWith(".jpg"))
        assertEquals(1200, kept.width)
        assertArrayEquals(photoBytes, kept.file.readBytes())
        assertFalse(ClipImages.isPng(kept.file))

        val shot = png(300, 200)
        val shotBytes = shot.readBytes()
        val screenshot = ClipImages.prepare(context, shot)!!
        assertTrue(screenshot.name.endsWith(".png"))
        assertArrayEquals(shotBytes, screenshot.file.readBytes())
        assertTrue(ClipImages.isPng(screenshot.file))

        // A JPEG's thumbnail outlives a prune like a PNG's does.
        val name = ClipboardHistory.addImage(context, kept)!!
        ClipboardHistory.prune(context)
        assertTrue(ClipImages.file(context, name).exists())
        assertTrue(ClipImages.thumb(context, name).exists())

        // The database is one per process, so leave no row for the next test.
        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        ClipboardHistory.delete(context, dao.findImage(name)!!.id)
    }

    @Test
    fun `a computer that only takes PNG gets a PNG copy of a JPEG`() {
        val kept = ClipImages.prepare(context, jpeg(640, 480))!!
        val copy = ClipImages.pngCopy(context, kept.file)!!
        assertTrue(ClipImages.isPng(copy))
        assertFalse(ClipImages.isPng(ClipImages.tempFile(context).apply { writeText("x") }))
    }

    @Test
    fun `a photo with an EXIF turn is redrawn rather than kept`() {
        val photo = jpeg(400, 300)
        val turned = runCatching {
            ExifInterface(photo.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            ExifInterface(photo.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
        }.getOrNull()
        // Only where the test runtime can write EXIF.
        assumeTrue(turned == ExifInterface.ORIENTATION_ROTATE_90)
        val bytes = photo.readBytes()
        val prepared = ClipImages.prepare(context, photo)!!
        assertFalse(bytes.contentEquals(prepared.file.readBytes()))
    }

    private fun jpeg(width: Int, height: Int): File = image(width, height, Bitmap.CompressFormat.JPEG)

    private fun png(width: Int, height: Int): File = image(width, height, Bitmap.CompressFormat.PNG)

    private fun image(width: Int, height: Int, format: Bitmap.CompressFormat): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val file = ClipImages.tempFile(context)
        file.outputStream().use { bitmap.compress(format, 90, it) }
        return file
    }
}
