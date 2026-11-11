package com.vkpdeveloper.ftw.clipboard

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(ClipImages.MAX_EDGE, first.width)
        val name = ClipboardHistory.addImage(context, first)!!
        assertTrue(ClipImages.file(context, name).exists())
        assertTrue(ClipImages.thumb(context, name).exists())

        // The same pixels again: already the newest entry, so nothing new.
        val again = ClipImages.prepare(context, jpeg(5000, 100))!!
        assertEquals(name, again.name)
        assertNull(ClipboardHistory.addImage(context, again))

        // Re-reading the stored PNG keeps its bytes, so it keeps its name.
        val stored = ClipImages.tempFile(context).also { ClipImages.file(context, name).copyTo(it, overwrite = true) }
        assertEquals(name, ClipImages.prepare(context, stored)!!.name)

        val dao = ClipboardDatabase.getInstance(context).clipboardDao()
        assertEquals(1, dao.images().size)
        ClipboardHistory.delete(context, dao.findImage(name)!!.id)
        assertFalse(ClipImages.file(context, name).exists())
        assertFalse(ClipImages.thumb(context, name).exists())
    }

    @Test
    fun `something that is not an image is refused and cleaned up`() {
        val junk = ClipImages.tempFile(context).apply { writeText("not an image") }
        assertNull(ClipImages.prepare(context, junk))
        assertFalse(junk.exists())
    }

    private fun jpeg(width: Int, height: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val file = ClipImages.tempFile(context)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file
    }
}
