package com.vkpdeveloper.ftw.index

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.vkpdeveloper.ftw.finance.ReceiptRows
import com.vkpdeveloper.ftw.helper.showToast
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * N69, the safe version: FTW never reads the screenshots folder. The user
 * picks screenshots in the system photo picker; their text is read on the
 * phone and kept in the [PersonalIndex], so typing a word in the drawer
 * finds them. Tapping a result opens the image.
 */
object ScreenshotSearch {
    private const val MAX_PICK = 30
    private val day = SimpleDateFormat("d MMM", Locale.US)

    val pickRequest get() = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val maxPick get() = MAX_PICK

    fun intent(context: Context): Intent = Intent(context, ScreenshotPickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Shown by FTW itself: gallery apps often can't open photo picker links. */
    fun viewIntent(context: Context, uri: String): Intent = Intent(context, ScreenshotViewActivity::class.java)
        .setData(Uri.parse(uri))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun label(at: Long): String = day.format(at)

    /** Reads and indexes one picked image. False when it held no text. */
    suspend fun add(context: Context, uri: Uri): Boolean {
        // Picker grants end with the process unless kept.
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val image = runCatching { InputImage.fromFilePath(context, uri) }.getOrNull() ?: return false
        val result = runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image).await() }.getOrNull()
            ?: return false
        val text = ReceiptRows.join(
            result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                line.boundingBox?.let { ReceiptRows.Piece(line.text, it.left, it.top, it.bottom) }
            },
        )
        if (text.isBlank()) return false
        val at = takenAt(context, uri) ?: System.currentTimeMillis()
        PersonalIndex.put(context, IndexSource.SCREENSHOT, uri.toString(), label(at), text, at)
        return true
    }

    private fun takenAt(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 } else null
        }
    }.getOrNull()
}

class ScreenshotPickActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ScreenshotSearch.maxPick)) { uris ->
        if (uris.isEmpty()) finish() else read(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) picker.launch(ScreenshotSearch.pickRequest)
    }

    private fun read(uris: List<Uri>) {
        lifecycleScope.launch {
            val context = applicationContext
            val added = withContext(Dispatchers.IO) { uris.count { ScreenshotSearch.add(context, it) } }
            showToast(
                when (added) {
                    0 -> "No text found in those pictures"
                    1 -> "1 screenshot added to search"
                    else -> "$added screenshots added to search"
                },
            )
            finish()
        }
    }
}

/** The picked screenshot, full screen. Tap or Back closes it. */
class ScreenshotViewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        val view = android.widget.ImageView(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setOnClickListener { finish() }
        }
        setContentView(view)
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openInputStream(uri)?.use(android.graphics.BitmapFactory::decodeStream) }.getOrNull()
            }
            if (bitmap == null) {
                showToast("That screenshot is gone")
                finish()
            } else {
                view.setImageBitmap(bitmap)
            }
        }
    }
}
