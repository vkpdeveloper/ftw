package com.vkpdeveloper.ftw.finance

import android.app.Service
import android.content.res.ColorStateList
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MoneyLogOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var activePending: PendingMoneyTransaction? = null
    private var selectedCategory: String = AppConfig.DEFAULT_CATEGORIES.first()
    private var categories: List<String> = AppConfig.DEFAULT_CATEGORIES
    private lateinit var amountInput: EditText
    private lateinit var accountInput: EditText
    private lateinit var remarkInput: EditText
    private var categoryChipRow: View? = null
    private val chipsByCategory = mutableMapOf<String, TextView>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var prepareJob: Job? = null

    private val isDarkTheme: Boolean
        get() = Prefs(this).appTheme != AppCompatDelegate.MODE_NIGHT_NO
    private val textColor: Int
        get() = if (isDarkTheme) Color.WHITE else Color.BLACK
    private val mutedTextColor: Int
        get() = if (isDarkTheme) 0xB3FFFFFF.toInt() else 0xB3000000.toInt()
    private val panelColor: Int
        get() = if (isDarkTheme) 0xE6000000.toInt() else 0xE6FFFFFF.toInt()
    private val borderColor: Int
        get() = if (isDarkTheme) 0x80FFFFFF.toInt() else 0x80000000.toInt()
    private val chipIdleColor: Int
        get() = if (isDarkTheme) 0x33FFFFFF.toInt() else 0x14000000.toInt()
    private val chipSelectedColor: Int
        get() = if (isDarkTheme) Color.WHITE else Color.BLACK
    private val chipSelectedTextColor: Int
        get() = if (isDarkTheme) Color.BLACK else Color.WHITE
    private val dimColor: Int
        get() = if (isDarkTheme) 0x99000000.toInt() else 0x99FFFFFF.toInt()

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
        prepareAndShow(pending)
        return START_STICKY
    }

    override fun onDestroy() {
        prepareJob?.cancel()
        scope.coroutineContext[Job]?.cancel()
        removeOverlay()
        super.onDestroy()
    }

    private fun prepareAndShow(pending: PendingMoneyTransaction) {
        prepareJob?.cancel()
        prepareJob = scope.launch {
            val loadedCategories = withContext(Dispatchers.IO) {
                AppConfigStore.loadCategories(this@MoneyLogOverlayService)
            }
            val mapped = withContext(Dispatchers.IO) {
                AppConfigStore.loadMerchantCategory(this@MoneyLogOverlayService, pending.merchant)
            }
            categories = loadedCategories.ifEmpty { AppConfig.DEFAULT_CATEGORIES }
            selectedCategory = mapped?.takeIf { it in categories }
                ?: mapped
                ?: categories.first()
            // If mapped category isn't in the list (user removed it), still allow it
            // — fall back to first category instead so chip row stays consistent.
            if (selectedCategory !in categories) selectedCategory = categories.first()
            showOverlay(pending)
        }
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
            setBackgroundColor(dimColor)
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
            background = roundedPanelBackground()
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

        val isReconciliation = pending.source == "reconciliation"
        panel.addView(text(if (isReconciliation) "Day-end check" else "Log spend", large = true))
        panel.addView(text(detectedText(pending), muted = true).apply {
            setPadding(0, 12.dp(), 0, 0)
        })

        panel.addView(label("Amount"))
        amountInput = input(pending.amount.toString()).also { panel.addView(it) }

        panel.addView(label("Category"))
        panel.addView(buildCategoryChips(pending))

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

    private fun buildCategoryChips(pending: PendingMoneyTransaction): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chipsByCategory.clear()
        categories.forEach { category ->
            val chip = createChip(category).apply {
                setOnClickListener {
                    if (selectedCategory == category) return@setOnClickListener
                    selectedCategory = category
                    refreshChipStyles()
                }
            }
            chipsByCategory[category] = chip
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = 8.dp()
            }
            row.addView(chip, lp)
        }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, 8.dp(), 0, 4.dp())
            addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        categoryChipRow = scroller
        refreshChipStyles()
        return scroller
    }

    private fun createChip(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setPadding(14.dp(), 8.dp(), 14.dp(), 8.dp())
        isClickable = true
        isFocusable = true
    }

    private fun refreshChipStyles() {
        chipsByCategory.forEach { (category, chip) ->
            val selected = category == selectedCategory
            chip.setTextColor(if (selected) chipSelectedTextColor else textColor)
            chip.background = chipBackground(selected)
            chip.setTypeface(chip.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun chipBackground(selected: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 999f
        setColor(if (selected) chipSelectedColor else chipIdleColor)
        if (!selected) setStroke(1.dp(), borderColor)
    }

    private fun save() {
        val pending = activePending ?: return
        val amount = amountInput.text.toString().trim().toDoubleOrNull()
        val accountId = accountInput.text.toString().trim()
        if (amount == null || (amount <= 0.0 && pending.source != "reconciliation")) {
            showToast("Confirm the amount")
            return
        }
        if (accountId.isBlank()) {
            showToast("Select the bank account")
            return
        }
        val chosenCategory = selectedCategory
        MoneyLogRepository(this).finalizePending(
            pending = pending,
            amount = amount,
            category = chosenCategory,
            accountId = accountId,
            remark = remarkInput.text.toString().trim(),
        ).onSuccess {
            // Remember merchant→category so the next payment to this merchant
            // pre-selects the right category. Skip reconciliation entries since
            // they don't carry a real merchant.
            if (pending.source != "reconciliation" && pending.merchant.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    AppConfigStore.saveMerchantCategory(
                        this@MoneyLogOverlayService,
                        pending.merchant,
                        chosenCategory,
                    )
                }
            }
            removeOverlay()
            val next = MoneyLogRepository(this).firstPending()
            if (next == null) {
                stopSelf()
            } else {
                activePending = next
                prepareAndShow(next)
            }
        }.onFailure {
            showToast(it.message ?: "Could not save money log")
        }
    }

    private fun removeOverlay() {
        overlayView?.let { windowManager?.removeView(it) }
        overlayView = null
        chipsByCategory.clear()
        categoryChipRow = null
    }

    private fun detectedText(pending: PendingMoneyTransaction): String = listOfNotNull(
        if (pending.source == "reconciliation") "Enter a missing spend, or save 0 if nothing is missing." else "${CurrencyController.symbolFor(Prefs(this))}${pending.detectedAmount}",
        pending.bankName.takeIf { it.isNotBlank() },
        pending.accountLast4.takeIf { it.isNotBlank() }?.let { "A/C $it" },
        pending.merchant.takeIf { it.isNotBlank() }
    ).joinToString("  ")

    private fun label(value: String): TextView = text(value, bold = true).apply {
        setPadding(0, 16.dp(), 0, 0)
    }

    private fun text(
        value: String,
        large: Boolean = false,
        bold: Boolean = false,
        muted: Boolean = false,
    ): TextView = TextView(this).apply {
        text = value
        setTextColor(if (muted) mutedTextColor else textColor)
        textSize = if (large) 28f else 16f
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun input(value: String): EditText = EditText(this).apply {
        setText(value)
        setSingleLine(true)
        setTextColor(textColor)
        setHintTextColor(if (isDarkTheme) 0xCCFFFFFF.toInt() else 0xCC000000.toInt())
        backgroundTintList = ColorStateList.valueOf(borderColor)
    }

    private fun roundedPanelBackground(): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(panelColor)
            cornerRadius = 24.dp().toFloat()
            setStroke(1.dp(), borderColor)
        }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
}
