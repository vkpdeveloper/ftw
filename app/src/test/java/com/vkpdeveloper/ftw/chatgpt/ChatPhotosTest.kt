package com.vkpdeveloper.ftw.chatgpt

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.network.parseCodexModels
import com.vkpdeveloper.ftw.data.Prefs
import java.io.File
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Photos in chat (C19). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPhotosTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val requests = mutableListOf<CodexResponseRequest>()
    private lateinit var viewModel: ChatGptViewModel

    @Before
    fun setUp() {
        Prefs(app).apply {
            chatGptEnabled = true
            chatGptPersonaOnboardingDone = true
        }
        viewModel = ChatGptViewModel(app, OkHttpClient()) { request ->
            if (request.promptCacheKey?.startsWith("ftw-chat") != true) requests += request
            flow {
                emit(CodexStreamEvent.TextDelta("A receipt for 240."))
                emit(CodexStreamEvent.Completed(null, null, null))
            }
        }
        idle()
    }

    private fun photo(name: String): Uri {
        val file = File(app.cacheDir, name)
        file.outputStream().use { Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file)
    }

    @Test
    fun `a photo with no text goes out as an input image and shows as a thumbnail`() {
        viewModel.attachPhotos(listOf(photo("receipt.png"), Uri.fromFile(File(app.cacheDir, "gone.png"))))
        settleOn { viewModel.uiState.value.photos.isNotEmpty() }
        assertEquals(1, viewModel.uiState.value.photos.size)

        viewModel.sendMessage()
        settleOn { !viewModel.uiState.value.isResponding }

        val sent = requests.single().input.last() as CodexInputItem.Raw
        val content = JSONObject(sent.json).getJSONArray("content")
        assertEquals("only the image, no empty text part", 1, content.length())
        assertEquals("input_image", content.getJSONObject(0).getString("type"))
        assertTrue(content.getJSONObject(0).getString("image_url").startsWith("data:image/jpeg;base64,"))

        val state = viewModel.uiState.value
        assertTrue(state.photos.isEmpty())
        val shown = state.messages.first { it.role == ChatGptMessageUi.Role.USER }
        assertEquals(1, shown.photos.size)
        assertTrue("thumbnail is far smaller", shown.photos[0].length * 4 < content.getJSONObject(0).getString("image_url").length)
    }

    @Test
    fun `a model that lists only text hides the photo button`() {
        val models = parseCodexModels(
            JSONObject("""{"models":[{"slug":"a","input_modalities":["text"]},{"slug":"b","input_modalities":["text","image"]},{"slug":"c"}]}"""),
        )
        assertEquals(listOf(false, true, true), models.map { it.acceptsImages })
        val state = ChatGptUiState(model = "a", availableModels = models.map { ChatGptModelOption(it.id, it.displayName, acceptsImages = it.acceptsImages) })
        assertFalse(state.acceptsPhotos)
        assertTrue(state.copy(model = "b").acceptsPhotos)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun settleOn(done: () -> Boolean) {
        repeat(300) {
            idle()
            if (done()) return
            Thread.sleep(10)
        }
        throw AssertionError("never settled")
    }
}
