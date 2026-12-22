package com.vkpdeveloper.ftw.link

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectedNotificationRenderTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun now() = all("36", "notnight", 1f)
    @Test fun night() = all("36", "night", 1f)
    @Test fun big() = all("36", "night", 1.3f)
    @Test fun huge() = all("36", "notnight", 2f)
    @Test @Config(sdk = [28]) fun pie() = all("28", "notnight", 1f)
    @Test @Config(sdk = [30]) fun eleven() = all("30", "night", 1f)

    private fun all(sdk: String, night: String, scale: Float) {
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-$night-420dpi")
        RuntimeEnvironment.setFontScale(scale)
        val n = LinkService.notification(context, listOf("macmini"), mic = true)
        val b = Notification.Builder.recoverBuilder(context, n)
        shot("after-open-$sdk-$night-$scale", b.createBigContentView())
        shot("after-closed-$sdk-$night-$scale", b.createContentView())
        val p = PendingIntent.getActivity(context, 0, Intent("a"), PendingIntent.FLAG_IMMUTABLE)
        val old = NotificationCompat.Builder(context, "link_connected").setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Connected to macmini").addAction(0, "Send clipboard", p).addAction(0, "Send screenshot", p).addAction(0, "Use as mic", p)
            .setShowWhen(false).build()
        shot("before-open-$sdk-$night-$scale", Notification.Builder.recoverBuilder(context, old).createBigContentView())
    }

    private fun shot(name: String, views: RemoteViews) {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(activity, android.R.style.Theme_DeviceDefault_DayNight)
        val parent = FrameLayout(themed)
        activity.setContentView(parent)
        parent.addView(views.apply(themed, parent))
        val width = (379 * context.resources.displayMetrics.density).toInt()
        parent.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        parent.layout(0, 0, width, parent.measuredHeight)
        val bitmap = Bitmap.createBitmap(width, parent.measuredHeight, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(bitmap))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP).chunked(2000).forEachIndexed { i, s -> println("@@PNG $name $i $s") }
    }
}
