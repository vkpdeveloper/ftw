package com.vkpdeveloper.ftw.link

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.content.Intent
import android.view.View
import android.view.View.MeasureSpec
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The "Connected to <computer>" notification as Android's own template draws it around ours. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectedNotificationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val actions = listOf(R.id.connected_clipboard, R.id.connected_screenshot, R.id.connected_mic)

    @Test
    fun `every action reads in full, large text included`() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val view = open(mic = true)
            val labels = actions.map { id ->
                val button = view.findViewById<Button>(id)
                assertEquals("shown at $scale", View.VISIBLE, button.visibility)
                assertWholeText(button, "at $scale")
                assertTrue("icon beside the label at $scale", button.compoundPaddingStart >= button.compoundDrawablesRelative[0].intrinsicWidth)
                assertTrue("easy to tap at $scale", button.height >= 48 * context.resources.displayMetrics.density)
                button.text.toString()
            }
            assertEquals(listOf("Send clipboard", "Send screenshot", "Use phone as mic"), labels)
        }
    }

    @Test
    fun `the mic is left out when no computer can take it`() {
        assertEquals(View.GONE, open(mic = false).findViewById<View>(R.id.connected_mic).visibility)
    }

    @Test
    fun `each line opens the same screen its button did`() {
        val expected = listOf(
            SendToComputerActivity::class.java.name to SendToComputerActivity.ACTION_CLIPBOARD,
            SendToComputerActivity::class.java.name to SendToComputerActivity.ACTION_SCREENSHOT,
            PhoneMicActivity::class.java.name to PhoneMicActivity.ACTION_TOGGLE,
        )
        val view = open(mic = true)
        val opened = actions.map { id ->
            view.findViewById<View>(id).performClick()
            val started: Intent? = shadowOf(context).nextStartedActivity
            assertNotNull("nothing opened", started)
            started!!.component?.className to started.action
        }
        assertEquals(expected, opened)
    }

    @Test
    fun `closed and open both name the computers`() {
        val notification = LinkService.notification(context, listOf("macmini", "MacBook"), mic = false)
        val title = "Connected to macmini and MacBook"
        assertEquals(title, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(title, open(mic = false, names = listOf("macmini", "MacBook")).findViewById<TextView>(R.id.connected_title).text.toString())
    }

    private fun open(mic: Boolean, names: List<String> = listOf("macmini")): View {
        val notification = LinkService.notification(context, names, mic)
        // In a window, because a line's icon is only placed once its reading direction is known.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        parent.addView(Notification.Builder.recoverBuilder(context, notification).createBigContentView().apply(activity, parent))
        val width = context.resources.displayMetrics.widthPixels
        parent.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        parent.layout(0, 0, width, parent.measuredHeight)
        return parent
    }

    private fun assertWholeText(view: TextView, where: String) {
        val layout = view.layout
        assertNotNull("${view.text} was laid out $where", layout)
        for (line in 0 until layout.lineCount) {
            assertEquals("${view.text} cut short $where", 0, layout.getEllipsisCount(line))
            assertTrue("${view.text} runs past its line $where", layout.getLineMax(line) <= layout.width)
        }
        assertEquals(view.text.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue("${view.text} runs past its bottom $where", layout.height <= view.height - view.totalPaddingTop - view.totalPaddingBottom)
    }
}
