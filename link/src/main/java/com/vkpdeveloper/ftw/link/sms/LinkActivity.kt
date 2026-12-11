package com.vkpdeveloper.ftw.link.sms

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.vkpdeveloper.ftw.link.R
import com.vkpdeveloper.ftw.link.calls.CallsLinkService
import com.vkpdeveloper.ftw.link.calls.CallsStore
import com.vkpdeveloper.ftw.link.files.FilesStore

/**
 * Three switches: text messages, call history and phone files on your computer, through ftw,
 * and a way into ftw's Computers page to pair one. Drawn like ftw's settings:
 * a black page, rounded cards and ftw's switch.
 * ftw opens this with [EXTRA_ASK] = [ASK_FILES] on Android 10 and older,
 * where phone files is a runtime permission only Link can ask for.
 */
class LinkActivity : Activity() {
    private lateinit var toggle: PillSwitch
    private lateinit var files: PillSwitch
    private lateinit var calls: PillSwitch
    private var askedOnce = false
    private var askedCallsOnce = false
    private var askedFilesOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toggle = PillSwitch(this)
        files = PillSwitch(this)
        calls = PillSwitch(this)
        val title = TextView(this).apply {
            text = "CalmOS Link"
            setTextColor(INK)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setPadding(dp(4), 0, 0, dp(20))
        }
        val shares = card(
            row("Text messages on your computer", "Read and send texts from a paired computer", toggle) {
                onToggle(!toggle.checked)
            },
            row("Call history on your computer", "See recent calls and call back from a paired computer", calls) {
                onCallsToggle(!calls.checked)
            },
            row("Phone files on your computer", "Needs All files access", files) { askFiles() },
        )
        val computers = card(row("Computers", null, pill("Open in ftw")) { openComputers() })
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(72), dp(20), dp(24))
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(shares, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })
            addView(computers, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(page, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.isNavigationBarContrastEnforced = false
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        if (intent?.getStringExtra(EXTRA_ASK) == ASK_FILES && !FilesStore.granted(this)) askFiles()
    }

    /** ftw's Settings > Computers, where a computer is paired. */
    private fun openComputers() {
        val open = Intent(Intent.ACTION_MAIN)
            .setClassName(getString(R.string.launcher_package), "com.vkpdeveloper.ftw.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_SETTINGS_PANE, "COMPUTERS")
        try {
            startActivity(open)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Install ftw first", Toast.LENGTH_SHORT).show()
        }
    }

    private fun card(vararg rows: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(CARD)
            cornerRadius = dp(20).toFloat()
        }
        clipToOutline = true
        rows.forEachIndexed { index, row ->
            if (index > 0) addView(View(context).apply { setBackgroundColor(DIVIDER) }, LinearLayout.LayoutParams(MATCH_PARENT, 1).apply {
                marginStart = dp(18)
            })
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun row(title: String, subtitle: String?, trailing: View, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(18), dp(12), dp(18), dp(12))
        setOnClickListener { onClick() }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title
                setTextColor(INK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            })
            if (subtitle != null) addView(TextView(context).apply {
                text = subtitle
                setTextColor(DIM)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(2), 0, 0)
            })
        }
        addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(trailing, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(12) })
    }

    /** ftw's small button: bold text in a soft pill. Taps go to its row. */
    private fun pill(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(INK)
        typeface = Typeface.DEFAULT_BOLD
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = GradientDrawable().apply {
            setColor(RAISED)
            cornerRadius = dp(100).toFloat()
        }
        isClickable = false
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val on = SmsStore.enabled(this)
        val granted = SmsStore.granted(this)
        toggle.checked = on && granted
        files.checked = FilesStore.granted(this)
        calls.checked = CallsStore.ready(this)
        SmsLinkService.readyChanged(this)
        CallsLinkService.readyChanged(this)
    }

    /** Either way the answer lives with Android: its All files access page, or the storage prompt. */
    private fun askFiles() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", packageName, null)))
            return
        }
        val blocked = askedFilesOnce && FilesStore.legacyPermissions.any { !shouldShowRequestPermissionRationale(it) }
        if (FilesStore.granted(this) || blocked) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        askedFilesOnce = true
        requestPermissions(FilesStore.legacyPermissions, FILES_REQUEST)
    }

    private fun onToggle(on: Boolean) {
        if (!on) {
            SmsStore.setEnabled(this, false)
            render()
            return
        }
        SmsStore.setEnabled(this, true)
        if (SmsStore.granted(this)) return render()
        val blocked = askedOnce && SmsStore.permissions.any { !shouldShowRequestPermissionRationale(it) }
        if (blocked) {
            // Android stops showing the prompt after two refusals; the switch lives in app info.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        askedOnce = true
        requestPermissions(SmsStore.permissions, 1)
    }

    /** Call history: its own switch and the call log permission, asked for only when turned on. */
    private fun onCallsToggle(on: Boolean) {
        CallsStore.setEnabled(this, on)
        if (!on || CallsStore.granted(this)) return render()
        val blocked = askedCallsOnce && CallsStore.permissions.any { !shouldShowRequestPermissionRationale(it) }
        if (blocked) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        askedCallsOnce = true
        requestPermissions(CallsStore.permissions, CALLS_REQUEST)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val refused = grantResults.any { it != PackageManager.PERMISSION_GRANTED }
        when (requestCode) {
            FILES_REQUEST -> Unit
            CALLS_REQUEST -> if (refused) CallsStore.setEnabled(this, false)
            else -> if (refused) SmsStore.setEnabled(this, false)
        }
        render()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ASK = "ask"
        const val ASK_FILES = "files"
        private const val FILES_REQUEST = 2
        private const val CALLS_REQUEST = 3

        /** ftw's DockHandoff.EXTRA_SETTINGS_PANE: ftw opens only the pages it allows from outside. */
        private const val EXTRA_SETTINGS_PANE = "com.vkpdeveloper.ftw.extra.SETTINGS_PANE"

        // ftw's dark settings: white ink, cards a step up from black.
        private const val INK = Color.WHITE
        private const val DIM = 0x73FFFFFF
        private const val CARD = 0x12FFFFFF
        private const val RAISED = 0x1FFFFFFF
        private const val DIVIDER = 0x14FFFFFF
    }
}

/** ftw's switch: a white track with a black knob when on, an outlined dim track when off. Display only; its row takes the tap. */
private class PillSwitch(context: Context) : View(context) {
    var checked = false
        set(value) {
            field = value
            invalidate()
            // The row is what screen readers land on, so it carries the state.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) (parent as? View)?.stateDescription = if (value) "On" else "Off"
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((52 * density).toInt(), (32 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val border = 2 * density
        track.set(border / 2, border / 2, width - border / 2, height - border / 2)
        val radius = track.height() / 2
        if (checked) {
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawRoundRect(track, radius, radius, paint)
            paint.color = Color.BLACK
            canvas.drawCircle(width - height / 2f, height / 2f, 12 * density, paint)
        } else {
            paint.style = Paint.Style.FILL
            paint.color = 0x1FFFFFFF
            canvas.drawRoundRect(track, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = border
            paint.color = 0x80FFFFFF.toInt()
            canvas.drawRoundRect(track, radius, radius, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(height / 2f, height / 2f, 8 * density, paint)
        }
    }
}
