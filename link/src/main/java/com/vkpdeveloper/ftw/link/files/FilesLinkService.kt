package com.vkpdeveloper.ftw.link.files

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File

/**
 * Phone files for the launcher. Android only lets apps signed like this one
 * bind it (the FILES_BRIDGE signature permission on the manifest entry), and
 * every path goes through [FilesStore.resolve] before it touches storage.
 */
class FilesLinkService : Service() {
    private val binder = object : IFilesLink.Stub() {
        override fun ready(): Boolean = FilesStore.granted(this@FilesLinkService)

        override fun roots(): String = guarded { FilesStore.rootsJson(this@FilesLinkService) }

        override fun list(path: String, offset: Int): String = guarded { FilesStore.list(this@FilesLinkService, path, offset) }

        override fun stat(path: String): String = guarded { FilesStore.stat(this@FilesLinkService, path) }

        override fun openRead(path: String): ParcelFileDescriptor = guarded {
            open(FilesStore.readable(this@FilesLinkService, path), ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun create(folder: String, name: String): String = guarded { FilesStore.create(this@FilesLinkService, folder, name) }

        override fun openWrite(path: String): ParcelFileDescriptor = guarded {
            val mode = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            open(FilesStore.writable(this@FilesLinkService, path), mode)
        }

        override fun written(path: String) = guarded {
            FilesStore.scan(this@FilesLinkService, FilesStore.resolve(this@FilesLinkService, path))
        }

        override fun mkdir(folder: String, name: String): String = guarded { FilesStore.mkdir(this@FilesLinkService, folder, name) }

        override fun rename(path: String, name: String): String = guarded { FilesStore.rename(this@FilesLinkService, path, name) }

        override fun delete(paths: Array<String>): Int = guarded { FilesStore.delete(this@FilesLinkService, paths) }
    }

    private fun open(file: File, mode: Int): ParcelFileDescriptor =
        runCatching { ParcelFileDescriptor.open(file, mode) }
            .getOrElse { throw FilesError.of(FilesError.FAILED, "Could not open ${file.name}") }

    /** Refuses everything until All files access is on; other failures come back as plain words. */
    private fun <T> guarded(work: () -> T): T {
        if (!FilesStore.granted(this)) throw FilesError.of(FilesError.DENIED, "Allow All files access for CalmOS Link")
        return try {
            work()
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            Log.w("FilesLinkService", "files call failed", e)
            throw FilesError.of(FilesError.FAILED, e.message ?: "Could not do that")
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}
