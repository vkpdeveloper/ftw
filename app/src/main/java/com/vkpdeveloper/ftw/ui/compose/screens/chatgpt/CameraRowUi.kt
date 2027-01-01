package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.attachments.CameraRow
import com.vkpdeveloper.ftw.chatgpt.attachments.CameraRowLayout
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.chatgpt.attachments.PhotoAccess
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import java.io.File

/*
 * The + sheet's camera row: the live camera, then the latest photos, picked
 * in tap order. Drawn inside FtwSheet, whose 20dp side padding these widen
 * to the sheet's 16dp.
 */

/** First tap only: what Turn on is for, before Android asks for Camera and Photos. */
@Composable
internal fun CameraRowExplainer(onTurnOn: () -> Unit, onNotNow: () -> Unit) {
    Column(modifier = Modifier.bleed(4.dp)) {
        Column(modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.drawable.scene_live, R.drawable.scene_hills, R.drawable.scene_cat).forEach { scene ->
                    Image(
                        painter = painterResource(scene),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            FtwText(
                text = "Camera and photos, right here",
                style = FtwTheme.typography.textSmallBold.copy(fontSize = 22.sp, letterSpacing = (-0.01).em),
            )
            Spacer(Modifier.height(8.dp))
            FtwText(
                text = "Tap + to see your camera and latest photos. Nothing is sent until you send it.",
                style = FtwTheme.typography.textSmall.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = FtwTheme.colors.primary.copy(alpha = 0.5f),
            )
        }
        Spacer(Modifier.height(16.dp))
        SolidButton("Turn on", onClick = onTurnOn)
        Box(
            modifier = Modifier
                .padding(top = 8.dp, bottom = 10.dp)
                .fillMaxWidth()
                .height(52.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onNotNow),
            contentAlignment = Alignment.Center,
        ) {
            FtwText(text = "Not now", style = FtwTheme.typography.textSmall)
        }
    }
}

/**
 * Every later tap: "All photos", the tile row, then Files, which gives way
 * to one Add button while photos are picked. [room] is how many more the
 * composer takes.
 */
@Composable
internal fun CameraRowSheet(
    layout: CameraRowLayout,
    room: Int,
    onLiveCamera: () -> Unit,
    onCameraOff: () -> Unit,
    onAllPhotos: () -> Unit,
    onFiles: () -> Unit,
    onAdd: (List<Uri>) -> Unit,
) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(emptyList<Uri>()) }
    val photos by produceState(emptyList<Uri>(), layout.recentPhotos) {
        if (layout.recentPhotos) value = CameraRow.recentPhotos(context)
    }
    Column(modifier = Modifier.bleed(4.dp).padding(top = 2.dp, bottom = 10.dp)) {
        Box(modifier = Modifier.fillMaxWidth().height(34.dp)) {
            if (!layout.photosTile) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .height(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onAllPhotos)
                        .padding(horizontal = 4.dp),
                ) {
                    FtwText(
                        text = "All photos",
                        style = FtwTheme.typography.textSmallBold.copy(fontSize = 15.sp),
                        modifier = Modifier.height(24.dp).wrapContentHeight(Alignment.CenterVertically),
                    )
                }
            }
        }
        LazyRow(
            modifier = Modifier.bleed(16.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "camera") {
                if (layout.liveCamera) LiveCameraTile(onLiveCamera) else IconTile("Camera", R.drawable.ic_hi_camera, onCameraOff)
            }
            if (layout.photosTile) {
                item(key = "photos") { IconTile("Photos", R.drawable.ic_hi_image, onAllPhotos) }
            }
            items(photos, key = { it }) { uri ->
                PhotoTile(uri, order = picked.indexOf(uri) + 1) {
                    val next = CameraRow.toggle(picked, uri, room)
                    if (next == null) {
                        FtwToast.show(context, ToastMessage("Up to ${ChatAttachments.MAX_PER_MESSAGE} at a time"))
                    } else {
                        picked = next
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (picked.isEmpty()) {
            SheetAction(label = "Files", icon = R.drawable.ic_hi_folder, onClick = onFiles)
        } else {
            SolidButton(CameraRow.addLabel(picked.size)) { onAdd(picked) }
        }
    }
}

@Composable
private fun LiveCameraTile(onClick: () -> Unit) {
    // The row drops tiles that scroll out of sight, which would unbind the camera and bring it back blank.
    val tile = LocalPinnableContainer.current
    DisposableEffect(tile) {
        val pin = tile?.pin()
        onDispose { pin?.release() }
    }
    Box(
        modifier = Modifier
            .size(TILE)
            .then(tileSurface())
            .clickable(onClickLabel = "Open camera", role = Role.Button, onClick = onClick),
    ) {
        CameraPreview(lensFacing = CameraSelector.LENS_FACING_BACK, modifier = Modifier.fillMaxSize(), small = true)
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_camera),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** Camera or Photos without access: the icon and its name, opening the system's own screen. */
@Composable
private fun IconTile(label: String, @DrawableRes icon: Int, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .size(TILE)
            .then(tileSurface())
            .clickable(role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = FtwTheme.colors.primary,
            modifier = Modifier.size(26.dp),
        )
        FtwText(text = label, style = FtwTheme.typography.textSmall.copy(fontSize = 14.sp))
    }
}

/** [order] is its place among the picked photos, 0 when not picked. */
@Composable
private fun PhotoTile(uri: Uri, order: Int, onClick: () -> Unit) {
    val bitmap = rememberThumbnail(uri, TILE_PX)
    Box(
        modifier = Modifier
            .size(TILE)
            .then(tileSurface())
            .clickable(onClickLabel = if (order > 0) "Unpick photo" else "Pick photo", role = Role.Checkbox, onClick = onClick),
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (order > 0) Box(Modifier.fillMaxSize().border(3.dp, PICK_WHITE, TILE_SHAPE))
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (order > 0) PICK_WHITE else Color.Black.copy(alpha = 0.2f))
                .border(2.dp, if (order > 0) PICK_WHITE else Color.White.copy(alpha = 0.9f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (order > 0) {
                FtwText(
                    text = order.toString(),
                    style = FtwTheme.typography.textSmallBold.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    color = Color.Black,
                )
            }
        }
    }
}

/**
 * FTW's own camera, full screen: close and flash on top, the preview, then
 * the latest photo, the shutter and flip. One tap on the shutter saves the
 * shot and hands it to [onTaken]; there is no review step.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatCamera(onTaken: (Uri) -> Unit, onAllPhotos: () -> Unit, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val context = LocalContext.current
        var lens by remember { mutableStateOf(CameraSelector.LENS_FACING_BACK) }
        var flash by remember { mutableStateOf(false) }
        var hasFlash by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        val capture = remember(lens) { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
        capture.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        val canFlip = remember {
            val pm = context.packageManager
            pm.hasSystemFeature(PackageManager.FEATURE_CAMERA) && pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        }
        val latest by produceState<Uri?>(null) {
            if (CameraRow.photoAccess(context) != PhotoAccess.NONE) {
                value = CameraRow.recentPhotos(context, limit = 1).firstOrNull()
            }
        }

        fun shoot() {
            if (saving) return
            saving = true
            val file = newCameraFile(context)
            capture.takePicture(
                ImageCapture.OutputFileOptions.Builder(file).build(),
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        onTaken(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
                    }

                    override fun onError(exception: ImageCaptureException) {
                        saving = false
                        FtwToast.show(context, ToastMessage("Couldn't take the photo"))
                    }
                },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                // Home hides the status bar; keep its room anyway so close and flash don't touch the edge.
                .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.only(WindowInsetsSides.Top))
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CameraButton(R.drawable.ic_hi_close, "Close", iconSize = 20.dp, onClick = onClose)
                if (hasFlash) {
                    CameraButton(
                        icon = if (flash) R.drawable.ic_hi_flash else R.drawable.ic_hi_flash_off,
                        label = if (flash) "Flash on" else "Flash off",
                        iconSize = 20.dp,
                        onClick = { flash = !flash },
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .clip(TILE_SHAPE),
            ) {
                CameraPreview(
                    lensFacing = lens,
                    capture = capture,
                    modifier = Modifier.fillMaxSize(),
                    onBound = { hasFlash = it.cameraInfo.hasFlashUnit() },
                )
            }
            Spacer(Modifier.height(48.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LatestPhoto(latest, onAllPhotos)
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(4.dp, PICK_WHITE, CircleShape)
                        .clickable(enabled = !saving, onClickLabel = "Take photo", role = Role.Button, onClick = ::shoot),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(60.dp).clip(CircleShape).background(PICK_WHITE))
                }
                if (canFlip) {
                    CameraButton(R.drawable.ic_hi_flip, "Flip camera", iconSize = 22.dp) {
                        lens = if (lens == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun LatestPhoto(uri: Uri?, onClick: () -> Unit) {
    val bitmap = uri?.let { rememberThumbnail(it, LATEST_PX) }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CAMERA_BUTTON)
            .clickable(onClickLabel = "All photos", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(painterResource(R.drawable.ic_hi_image), contentDescription = null, tint = PICK_WHITE, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun CameraButton(@DrawableRes icon: Int, label: String, iconSize: Dp, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(CAMERA_BUTTON)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = label, tint = PICK_WHITE, modifier = Modifier.size(iconSize))
    }
}

/**
 * A live preview bound to the screen's lifecycle while this is shown, with
 * [capture] alongside when given. Leaving composition unbinds both, so the
 * camera (and its privacy light) turns off as the sheet or camera closes.
 */
@Composable
private fun CameraPreview(
    lensFacing: Int,
    modifier: Modifier,
    capture: ImageCapture? = null,
    small: Boolean = false,
    onBound: (Camera) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bound by rememberUpdatedState(onBound)
    // TextureView, so the preview clips to rounded corners inside a sheet.
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
    DisposableEffect(lifecycleOwner, lensFacing, capture, small) {
        val preview = Preview.Builder()
            .apply { if (small) setResolutionSelector(SMALL_PREVIEW) }
            .build()
            .also { it.setSurfaceProvider(view.surfaceProvider) }
        val useCases = listOfNotNull(preview, capture).toTypedArray()
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            val ready = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = ready
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            runCatching { ready.bindToLifecycle(lifecycleOwner, selector, *useCases) }.onSuccess { bound(it) }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            provider?.unbind(*useCases)
        }
    }
}

/** Thumbnails by photo and size, so reopening the sheet doesn't decode again. */
private val thumbnailCache = object : LruCache<String, ImageBitmap>(THUMB_CACHE_BYTES) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

@Composable
private fun rememberThumbnail(uri: Uri, sidePx: Int): ImageBitmap? {
    val context = LocalContext.current
    val cacheKey = "$uri@$sidePx"
    return produceState(thumbnailCache.get(cacheKey), cacheKey) {
        if (value != null) return@produceState
        value = CameraRow.thumbnail(context, uri, sidePx)?.asImageBitmap()?.also { thumbnailCache.put(cacheKey, it) }
    }.value
}

/** Thumbnails on screen hold their own reference, so none goes blank. */
internal fun clearThumbnails() = thumbnailCache.evictAll()

/** A fresh file for a shot. Older shots were already copied in, so they go. */
private fun newCameraFile(context: Context): File {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    return File(dir, "photo-${System.currentTimeMillis()}.jpg")
}

/** Lays this out [x] wider on each side than its parent allows, to undo the parent's padding. */
private fun Modifier.bleed(x: Dp): Modifier = layout { measurable, constraints ->
    val px = x.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(
            minWidth = constraints.minWidth + 2 * px,
            maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * px else constraints.maxWidth,
        ),
    )
    layout(placeable.width - 2 * px, placeable.height) { placeable.place(-px, 0) }
}

private val TILE = 104.dp
private val TILE_SHAPE = RoundedCornerShape(18.dp)
private const val TILE_PX = 312
private const val LATEST_PX = 144
private const val THUMB_CACHE_BYTES = 16 * 1024 * 1024
private val PICK_WHITE = Color(0xFFF2F2F2)
private val CAMERA_BUTTON = Color(0xFF1C1C1C)

// The dock tile is 56 dp; a full-resolution stream there only costs power.
private val SMALL_PREVIEW = ResolutionSelector.Builder()
    .setResolutionStrategy(
        ResolutionStrategy(android.util.Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
    )
    .build()

/** Glass: a frosted glass tile. */
@Composable
private fun tileSurface(): Modifier =
    if (isGlass) Modifier.glass(cornerRadius = 18.dp).clip(TILE_SHAPE) else Modifier.clip(TILE_SHAPE).background(dockSurface())
