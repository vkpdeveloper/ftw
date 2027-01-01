package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.PendingAttachmentUi
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachment
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachmentStore
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.chatgpt.attachments.CameraRow
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * The + in the composer. Its sheet shows the live camera and the latest
 * photos when FTW may use them, asking once on the first tap. Without that
 * access, Camera opens the phone's camera app and Photos the system photo
 * picker. Files always uses the document picker. [room] is how many more
 * attachments this message takes.
 */
@Composable
internal fun AttachButton(room: Int, onAdd: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var choosing by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(prefs.chatCameraRowAsked) }
    // Bumped when Android answers, so the open sheet reads access again.
    var answers by remember { mutableIntStateOf(0) }
    val photos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ChatAttachments.MAX_PER_MESSAGE),
    ) { uris ->
        PermissionFlowGuard.end()
        onAdd(uris)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        PermissionFlowGuard.end()
        onAdd(uris)
    }
    // Declaring CAMERA makes Android refuse to open the phone's camera app for
    // us while it is off, so the Camera tile asks for it and opens ours.
    val cameraAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        PermissionFlowGuard.end()
        if (granted) shooting = true else FtwToast.show(context, ToastMessage("Camera is off in Settings"))
    }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        PermissionFlowGuard.end()
        prefs.chatCameraRowAsked = true
        asked = true
        answers++
    }

    // Opening a picker counts as leaving FTW, which closes search and the chat
    // inside it. The guard keeps the chat open until the picker answers.
    fun openPicker(missing: String, launch: () -> Unit) {
        choosing = false
        PermissionFlowGuard.begin()
        try {
            launch()
        } catch (error: ActivityNotFoundException) {
            PermissionFlowGuard.end()
            FtwToast.show(context, ToastMessage(missing))
        }
    }
    fun openPhotoPicker() = openPicker("No photo picker on this phone") {
        photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val attachSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .then(
                if (isGlass) {
                    Modifier.glassPress(attachSource, pressedScale = 1.12f).size(44.dp).clip(CircleShape)
                        .clickable(attachSource, indication = null, onClickLabel = "Add photos or files", role = Role.Button) { choosing = true }
                } else {
                    Modifier.size(44.dp).clip(CircleShape)
                        .clickable(onClickLabel = "Add photos or files", role = Role.Button) { choosing = true }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_hi_plus),
            contentDescription = "Add photos or files",
            tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
    if (choosing) {
        val layout = remember(asked, answers) {
            CameraRow.layout(asked, CameraRow.cameraGranted(context), CameraRow.photoAccess(context))
        }
        FtwSheet(onDismiss = { choosing = false }) {
            if (layout.explainer) {
                CameraRowExplainer(
                    onTurnOn = {
                        PermissionFlowGuard.begin()
                        access.launch(CameraRow.permissions())
                    },
                    onNotNow = {
                        prefs.chatCameraRowAsked = true
                        asked = true
                    },
                )
            } else {
                CameraRowSheet(
                    layout = layout,
                    room = room,
                    onLiveCamera = {
                        choosing = false
                        shooting = true
                    },
                    onCameraOff = {
                        choosing = false
                        PermissionFlowGuard.begin()
                        cameraAccess.launch(Manifest.permission.CAMERA)
                    },
                    onAllPhotos = ::openPhotoPicker,
                    onFiles = { openPicker("No file picker on this phone") { files.launch(ChatAttachments.PICKER_MIME_TYPES) } },
                    onAdd = { uris ->
                        choosing = false
                        onAdd(uris)
                    },
                )
            }
        }
    }
    if (shooting) {
        ChatCamera(
            onTaken = { uri ->
                shooting = false
                onAdd(listOf(uri))
            },
            onAllPhotos = {
                shooting = false
                openPhotoPicker()
            },
            onClose = { shooting = false },
        )
    }
}

/** What waits in the composer: photo tiles and file chips, each with its own remove. */
@Composable
internal fun ComposerAttachments(pending: List<PendingAttachmentUi>, onRemove: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        // Padding inside the scroll, so tiles slide out at the pill's edge.
        modifier = modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        pending.forEach { item ->
            key(item.key) {
                if (item.kind == ChatAttachment.Kind.IMAGE) PendingPhoto(item, onRemove) else PendingFile(item, onRemove)
            }
        }
    }
}

@Composable
private fun PendingPhoto(item: PendingAttachmentUi, onRemove: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(modifier = Modifier.size(TILE)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(FtwTheme.colors.primary.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            val ready = item.attachment
            val bitmap = ready?.let { rememberAttachmentBitmap(it.id, TILE_PX) }
            if (bitmap != null) {
                Image(bitmap, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_hi_image),
                    contentDescription = "Adding photo",
                    tint = dimColor(),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // Over a photo the mark needs its own backing to read on any picture.
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(28.dp)
                .clickable(onClickLabel = "Remove photo", role = Role.Button) { onRemove(item.key) },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier.size(20.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = "Remove photo",
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun PendingFile(item: PendingAttachmentUi, onRemove: (String) -> Unit) {
    val ready = item.attachment
    Row(
        modifier = Modifier
            .height(TILE)
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(FtwTheme.colors.primary.copy(alpha = 0.08f))
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (ready == null) {
                // Determinate: it fills as the copy runs, and stops when it is done.
                CircularProgressIndicator(
                    progress = { item.progress ?: 0f },
                    modifier = Modifier.size(18.dp),
                    color = FtwTheme.colors.primary,
                    trackColor = FtwTheme.colors.primary.copy(alpha = 0.15f),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_hi_file),
                    contentDescription = null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(modifier = Modifier.padding(start = 10.dp).weight(1f, fill = false)) {
            FtwText(
                text = ready?.name ?: "Adding file",
                style = rowStyle(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ready?.let {
                FtwText(text = fileSubline(it), style = subStyle(), color = dimColor(), maxLines = 1)
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clickable(onClickLabel = "Remove file", role = Role.Button) { onRemove(item.key) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_close),
                contentDescription = "Remove file",
                tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private fun fileSubline(attachment: ChatAttachment): String =
    "${attachment.typeLabel} · ${ChatAttachments.sizeLabel(attachment.sizeBytes)}"

/**
 * A sent message's photos and files, right-aligned above its text. One photo
 * keeps its shape; several sit as square tiles. Tapping a photo opens it full
 * screen; tapping a file opens it in an app that reads it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageAttachments(attachments: List<ChatAttachment>, maxWidthFraction: Float) {
    val context = LocalContext.current
    var viewing by remember { mutableStateOf<ChatAttachment?>(null) }
    val photos = attachments.filter { it.kind == ChatAttachment.Kind.IMAGE }
    val files = attachments.filter { it.kind == ChatAttachment.Kind.FILE }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        val rowWidth = maxWidth * maxWidthFraction
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (photos.size == 1) {
                val photo = photos.single()
                val ratio = if (photo.width > 0 && photo.height > 0) photo.width.toFloat() / photo.height else 1f
                SentPhoto(
                    attachment = photo,
                    sidePx = SINGLE_PX,
                    modifier = Modifier
                        .widthIn(max = minOf(rowWidth, SINGLE_PHOTO_MAX))
                        .heightIn(max = SINGLE_PHOTO_MAX)
                        .aspectRatio(ratio.coerceIn(0.5f, 2f)),
                    onOpen = { viewing = photo },
                )
            } else if (photos.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.widthIn(max = rowWidth),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    photos.forEach { photo ->
                        SentPhoto(photo, Modifier.size(SENT_TILE), SENT_PX, onOpen = { viewing = photo })
                    }
                }
            }
            files.forEach { file -> SentFile(file, Modifier.widthIn(max = rowWidth)) { openAttachment(context, file) } }
        }
    }
    viewing?.let { PhotoViewer(it, onDismiss = { viewing = null }) }
}

@Composable
private fun SentPhoto(attachment: ChatAttachment, modifier: Modifier, sidePx: Int, onOpen: () -> Unit) {
    val context = LocalContext.current
    val bitmap = rememberAttachmentBitmap(attachment.id, sidePx)
    val present = remember(attachment.id) { ChatAttachmentStore(context).file(attachment.id).isFile }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(FtwTheme.colors.primary.copy(alpha = 0.08f))
            .clickable(onClickLabel = "Open photo", role = Role.Button) {
                if (present) onOpen() else FtwToast.show(context, ToastMessage("This photo is no longer on this phone"))
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_hi_image),
                contentDescription = if (present) "Photo" else "Photo no longer on this phone",
                tint = dimColor(),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun SentFile(attachment: ChatAttachment, modifier: Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val present = remember(attachment.id) { ChatAttachmentStore(context).file(attachment.id).isFile }
    Row(
        modifier = modifier
            .then(
                if (isGlass) {
                    Modifier.glass(cornerRadius = 18.dp, tint = chatGlassTint(lighter = true)).clip(RoundedCornerShape(18.dp))
                } else {
                    Modifier.clip(RoundedCornerShape(18.dp)).background(dockSurface())
                },
            )
            .clickable(onClickLabel = "Open file", role = Role.Button) {
                if (present) onOpen() else FtwToast.show(context, ToastMessage("This file is no longer on this phone"))
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_hi_file),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = 0.75f),
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.padding(start = 10.dp)) {
            FtwText(text = attachment.name, style = rowStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            FtwText(
                text = if (present) fileSubline(attachment) else "No longer on this phone",
                style = subStyle(),
                color = dimColor(),
                maxLines = 1,
            )
        }
    }
}

private fun openAttachment(context: Context, attachment: ChatAttachment) {
    val file = ChatAttachmentStore(context).file(attachment.id)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, attachment.mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    // Leaving for the viewer would close a chat open in search. The leave
    // hint fires as the viewer opens, so a short window covers it.
    PermissionFlowGuard.begin(3_000)
    try {
        context.startActivity(view)
    } catch (error: ActivityNotFoundException) {
        PermissionFlowGuard.end()
        FtwToast.show(context, ToastMessage("No app on this phone opens ${attachment.typeLabel} files"))
    }
}

/**
 * One photo, full screen on the page's own background. Pinch or double tap
 * to zoom, drag to look around; back or the close button returns.
 */
@Composable
private fun PhotoViewer(attachment: ChatAttachment, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val bitmap = rememberAttachmentBitmap(attachment.id, ChatAttachments.IMAGE_MAX_SIDE)
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        var area by remember { mutableStateOf(IntSize.Zero) }
        fun clamp(value: Offset, at: Float): Offset {
            val maxX = area.width * (at - 1f) / 2f
            val maxY = area.height * (at - 1f) / 2f
            return Offset(value.x.coerceIn(-maxX, maxX), value.y.coerceIn(-maxY, maxY))
        }
        val transform = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
            offset = clamp(offset + pan, scale)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(FtwTheme.colors.primaryInverse)
                .onSizeChanged { area = it },
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { tap ->
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = DOUBLE_TAP_ZOOM
                                    val center = Offset(area.width / 2f, area.height / 2f)
                                    offset = clamp((center - tap) * (DOUBLE_TAP_ZOOM - 1f), DOUBLE_TAP_ZOOM)
                                }
                            })
                        }
                        .transformable(transform)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }
            Box(modifier = Modifier.statusBarsPadding().padding(12.dp)) {
                RoundIconButton(R.drawable.ic_hi_close, "Close", size = 44.dp, onClick = onDismiss)
            }
        }
    }
}

/** Decoded photos by id and size, so scrolling back through a chat doesn't decode again. */
private val bitmapCache = object : LruCache<String, ImageBitmap>(BITMAP_CACHE_BYTES) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

/** The stored photo decoded off the main thread, at least [minSidePx] on its short side when it has that much. */
@Composable
internal fun rememberAttachmentBitmap(id: String, minSidePx: Int): ImageBitmap? {
    val context = LocalContext.current
    val cacheKey = "$id@$minSidePx"
    return produceState(bitmapCache.get(cacheKey), cacheKey) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            val file = ChatAttachmentStore(context).file(id).takeIf { it.isFile } ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val shortSide = min(bounds.outWidth, bounds.outHeight)
            if (shortSide <= 0) return@withContext null
            var sample = 1
            // A tile only needs its own size; the viewer passes the full side.
            val target = if (minSidePx >= ChatAttachments.IMAGE_MAX_SIDE) max(bounds.outWidth, bounds.outHeight) else minSidePx
            while (shortSide / (sample * 2) >= target) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.asImageBitmap()
                ?.also { bitmapCache.put(cacheKey, it) }
        }
    }.value
}

/** Photos on screen hold their own reference, so none goes blank. */
internal fun clearAttachmentBitmaps() = bitmapCache.evictAll()

private val TILE = 56.dp
private const val TILE_PX = 168
private val SENT_TILE = 96.dp
private const val SENT_PX = 320
private const val SINGLE_PX = 640
private val SINGLE_PHOTO_MAX = 240.dp
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val BITMAP_CACHE_BYTES = 32 * 1024 * 1024
