package com.vkpdeveloper.ftw.link.sms

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.vkpdeveloper.ftw.link.files.FilesStore

/**
 * Two switches: text messages and phone files on your computer, through ftw.
 * ftw opens this with [EXTRA_ASK] = [ASK_FILES] on Android 10 and older,
 * where phone files is a runtime permission only Link can ask for.
 */
class LinkActivity : Activity() {
    private lateinit var toggle: Switch
    private lateinit var note: TextView
    private lateinit var files: Switch
    private var askedOnce = false
    private var askedFilesOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) Color.WHITE else Color.BLACK
        val dim = if (dark) 0x99FFFFFF.toInt() else 0x99000000.toInt()
        val pad = dp(24)
        val title = TextView(this).apply {
            text = "CalmOS Link"
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        }
        toggle = Switch(this).apply {
            text = "Text messages on your computer"
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, dp(32), 0, dp(8))
            setOnCheckedChangeListener { _, on -> onToggle(on) }
        }
        note = TextView(this).apply {
            setTextColor(dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        files = Switch(this).apply {
            text = "Phone files on your computer"
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, dp(32), 0, dp(8))
        }
        val filesNote = TextView(this).apply {
            setTextColor(dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            text = "Browse, download and add files on this phone from your computer. Needs All files access."
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP
                setBackgroundColor(if (dark) Color.BLACK else Color.WHITE)
                setPadding(pad, dp(72), pad, pad)
                addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(toggle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(note, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(files, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(filesNote, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.isNavigationBarContrastEnforced = false
        window.statusBarColor = if (dark) Color.BLACK else Color.WHITE
        if (intent?.getStringExtra(EXTRA_ASK) == ASK_FILES && !FilesStore.granted(this)) askFiles()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val on = SmsStore.enabled(this)
        val granted = SmsStore.granted(this)
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = on && granted
        toggle.setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        note.text = "Read and send texts from a computer paired in ftw > Settings > Computers."
        files.setOnCheckedChangeListener(null)
        files.isChecked = FilesStore.granted(this)
        files.setOnCheckedChangeListener { _, _ -> askFiles() }
        SmsLinkService.readyChanged(this)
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != FILES_REQUEST && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) SmsStore.setEnabled(this, false)
        render()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ASK = "ask"
        const val ASK_FILES = "files"
        private const val FILES_REQUEST = 2
    }
}
