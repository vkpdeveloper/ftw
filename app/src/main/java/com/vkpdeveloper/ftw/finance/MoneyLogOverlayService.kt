package com.vkpdeveloper.ftw.finance

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.helper.getColorFromAttr
import com.vkpdeveloper.ftw.helper.showToast

class MoneyLogOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var activePending: PendingMoneyTransaction? = null
    private var selectedCategoryIndex = 0
    private lateinit var amountInput: EditText
    private lateinit var accountInput: EditText
    private lateinit var remarkInput: EditText
    private lateinit var categoryText: TextView

    private val categories = listOf(
        "Food",
        "Shopping",
        "Travel",
        "Bills",
        "Health",
        "Home",
        "Subscriptions",
        "Cash",
        "Other"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (overlayView != null) return START_STICKY

        val pending = MoneyLogRepository(this).firstPending()
        if (pending == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        activePending = pending
        showOverlay(pending)
        return START_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    private fun showOverlay(pending: PendingMoneyTransaction) {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayView = createOverlayView(pending)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }
        windowManager?.addView(overlayView, params)
    }

    private fun createOverlayView(pending: PendingMoneyTransaction): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(getColorFromAttr(R.attr.dialogShadeColor))
            isClickable = true
            isFocusable = true
            setPadding(32.dp(), 32.dp(), 32.dp(), 32.dp())
        }
        val scroll = ScrollView(this).apply {
            isVerticalFadingEdgeEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.rounded_rectangle_dark)
            elevation = 8.dp().toFloat()
            setPadding(24.dp(), 24.dp(), 16.dp(), 24.dp())
        }
        scroll.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))
        root.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        panel.addView(text("Log spend", large = true))
        panel.addView(text(detectedText(pending)).apply {
            setPadding(0, 20.dp(), 0, 0)
        })

        panel.addView(label("Amount"))
        amountInput = input(pending.amount.toString()).also { panel.addView(it) }

        panel.addView(label("Category"))
        categoryText = text(categories[selectedCategoryIndex]).apply {
            setPadding(0, 8.dp(), 0, 8.dp())
            setOnClickListener {
                selectedCategoryIndex = (selectedCategoryIndex + 1) % categories.size
                text = categories[selectedCategoryIndex]
            }
        }
        panel.addView(categoryText)

        panel.addView(label("Bank account"))
        accountInput = input(pending.accountId).also { panel.addView(it) }

        panel.addView(label("Remark"))
        remarkInput = input("").also {
            it.hint = "Optional"
            panel.addView(it)
        }

        panel.addView(text("Save", bold = true).apply {
            textSize = 18f
            gravity = Gravity.END
            setPadding(8.dp(), 20.dp(), 8.dp(), 8.dp())
            setOnClickListener { save() }
        })

        return root
    }

    private fun save() {
        val pending = activePending ?: return
        val amount = amountInput.text.toString().trim().toDoubleOrNull()
        val accountId = accountInput.text.toString().trim()
        if (amount == null || amount <= 0.0) {
            showToast("Confirm the amount")
            return
        }
        if (accountId.isBlank()) {
            showToast("Select the bank account")
            return
        }
        MoneyLogRepository(this).finalizePending(
            pending = pending,
            amount = amount,
            category = categoryText.text.toString(),
            accountId = accountId,
            remark = remarkInput.text.toString().trim(),
        ).onSuccess {
            removeOverlay()
            val next = MoneyLogRepository(this).firstPending()
            if (next == null) {
                stopSelf()
            } else {
                activePending = next
                showOverlay(next)
            }
        }.onFailure {
            showToast(it.message ?: "Could not save money log")
        }
    }

    private fun removeOverlay() {
        overlayView?.let { windowManager?.removeView(it) }
        overlayView = null
    }

    private fun detectedText(pending: PendingMoneyTransaction): String = listOfNotNull(
        "INR ${pending.detectedAmount}",
        pending.bankName.takeIf { it.isNotBlank() },
        pending.accountLast4.takeIf { it.isNotBlank() }?.let { "A/C $it" },
        pending.merchant.takeIf { it.isNotBlank() }
    ).joinToString("  ")

    private fun label(value: String): TextView = text(value, bold = true).apply {
        setPadding(0, 16.dp(), 0, 0)
    }

    private fun text(value: String, large: Boolean = false, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            setTextColor(getColorFromAttr(R.attr.primaryColor))
            textSize = if (large) 28f else 16f
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun input(value: String): EditText = EditText(this).apply {
        setText(value)
        setSingleLine(true)
        setTextColor(getColorFromAttr(R.attr.primaryColor))
        setHintTextColor(getColorFromAttr(R.attr.primaryColorTrans80))
        backgroundTintList = android.content.res.ColorStateList.valueOf(
            getColorFromAttr(R.attr.primaryColorTrans50)
        )
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
}
