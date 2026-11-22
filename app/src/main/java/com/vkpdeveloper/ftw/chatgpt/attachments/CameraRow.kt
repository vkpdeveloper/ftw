package com.vkpdeveloper.ftw.chatgpt.attachments

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How much of the photo library Android lets FTW read. */
enum class PhotoAccess { NONE, PARTIAL, FULL }

/**
 * What the chat's + sheet shows. Camera and Photos degrade on their own: a
 * part without access falls back to its icon tile. Photos opens the system
 * photo picker; Camera asks for Camera on that tap, since Android won't open
 * the phone's camera app for an app that declares CAMERA without having it.
 */
data class CameraRowLayout(
    /** The first-tap sheet that asks for both. */
    val explainer: Boolean,
    /** First tile is the live camera, else the Camera icon tile. */
    val liveCamera: Boolean,
    /** Latest photos follow (only the allowed ones with partial access). */
    val recentPhotos: Boolean,
    /** The Photos icon tile, when FTW can't read the whole library. */
    val photosTile: Boolean,
)

object CameraRow {

    /**
     * [asked] is whether the explainer was ever answered. After that the
     * sheet never asks again; whatever Android said decides the tiles.
     */
    fun layout(asked: Boolean, camera: Boolean, photos: PhotoAccess): CameraRowLayout {
        val everything = camera && photos == PhotoAccess.FULL
        return CameraRowLayout(
            explainer = !asked && !everything,
            liveCamera = camera,
            recentPhotos = photos != PhotoAccess.NONE,
            photosTile = photos != PhotoAccess.FULL,
        )
    }

    /**
     * Taps [item] in or out of [picked], keeping tap order. Null when it is
     * new and [room] is already used up.
     */
    fun <T> toggle(picked: List<T>, item: T, room: Int): List<T>? = when {
        item in picked -> picked - item
        picked.size >= room -> null
        else -> picked + item
    }

    fun addLabel(count: Int): String = if (count == 1) "Add 1 photo" else "Add $count photos"

    fun cameraGranted(context: Context): Boolean = granted(context, Manifest.permission.CAMERA)

    fun photoAccess(context: Context): PhotoAccess = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && granted(context, Manifest.permission.READ_MEDIA_IMAGES) ->
            PhotoAccess.FULL
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.PARTIAL
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && granted(context, Manifest.permission.READ_EXTERNAL_STORAGE) ->
            PhotoAccess.FULL
        else -> PhotoAccess.NONE
    }

    /** Camera and Photos together, as the explainer's Turn on asks for them. */
    fun permissions(): Array<String> = buildList {
        add(Manifest.permission.CAMERA)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> add(Manifest.permission.READ_MEDIA_IMAGES)
            else -> add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }.toTypedArray()

    /** The newest photos first, at most [limit]. Empty without access. */
    suspend fun recentPhotos(context: Context, limit: Int = RECENT_LIMIT): List<Uri> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
        runCatching {
            context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID), null, null, sort)?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                buildList {
                    while (size < limit && cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(id)))
                }
            }
        }.getOrNull().orEmpty()
    }

    /** A small square-ish preview of [uri], [sidePx] or a little more on its short side. */
    suspend fun thumbnail(context: Context, uri: Uri, sidePx: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(uri, Size(sidePx, sidePx), null)
            } else {
                val resolver = context.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val shortSide = minOf(bounds.outWidth, bounds.outHeight)
                var sample = 1
                while (shortSide / (sample * 2) >= sidePx) sample *= 2
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            }
        }.getOrNull()
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private const val RECENT_LIMIT = 40
}
