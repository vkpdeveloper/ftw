package com.vkpdeveloper.ftw.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.os.Build
import android.text.InputType
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow

/** What was on screen when the assistant was opened over another app. */
data class ScreenSnapshot(
    val packageName: String,
    val appLabel: String,
    val text: String,
    val url: String?,
)

/**
 * Screen text the assistant may answer about (N18, A51). Android hands it to
 * the voice session only at the moment the assistant opens, and only while
 * "Use text from screen" is on in the phone's assistant settings. It lives in
 * memory until the next open and is never stored.
 *
 * Left out entirely: FTW itself, apps behind App lock, banking and payment
 * apps, and every app while Screen is off in What AI can use. Secure windows
 * (FLAG_SECURE) never reach us; the system sends no structure for them.
 */
object ScreenContext {
    /** Cleared when a session opens, set once the screen arrives. */
    val latest = MutableStateFlow<ScreenSnapshot?>(null)

    fun capture(context: Context, structure: AssistStructure?, content: AssistContent?): ScreenSnapshot? {
        val packageName = structure?.activityComponent?.packageName ?: return null
        if (!readable(context, packageName)) return null
        val lines = mutableListOf<String>()
        for (i in 0 until structure.windowNodeCount) collect(structure.getWindowNodeAt(i).rootViewNode, lines)
        val text = join(lines)
        if (text.isBlank()) return null
        val label = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
        return ScreenSnapshot(packageName, label, text, content?.webUri?.toString())
    }

    private fun readable(context: Context, packageName: String): Boolean {
        if (packageName == context.packageName) return false
        if (!AiGate.allows(context, AiScope.SCREEN)) return false
        val prefs = Prefs(context)
        if (prefs.appLockEnabled && packageName in prefs.appLockPackages) return false
        return !isMoneyApp(packageName)
    }

    private fun collect(node: AssistStructure.ViewNode?, out: MutableList<String>) {
        if (node == null || isSecret(node)) return
        val text = node.text?.toString() ?: node.contentDescription?.toString().takeIf { node.childCount == 0 }
        text?.let(out::add)
        for (i in 0 until node.childCount) collect(node.getChildAt(i), out)
    }

    private fun isSecret(node: AssistStructure.ViewNode): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && node.autofillHints?.any { "password" in it.lowercase() } == true) return true
        return Build.VERSION.SDK_INT >= 28 && isPasswordInput(node.inputType)
    }

    internal fun isPasswordInput(inputType: Int): Boolean {
        val kind = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return kind == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) ||
            kind == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            kind == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) ||
            kind == (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    /** Banks, wallets, UPI and trading apps, by the words their package names use. */
    internal fun isMoneyApp(packageName: String): Boolean {
        val name = packageName.lowercase()
        return MONEY_WORDS.any { it in name } || name in MONEY_APPS
    }

    /** Visible lines in order, blank and repeated ones dropped, capped for the model. */
    internal fun join(lines: List<String>): String {
        val seen = LinkedHashSet<String>()
        lines.forEach { line -> line.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }?.let(seen::add) }
        return seen.joinToString("\n").take(MAX_TEXT)
    }

    /** The screen as the model reads it: data inside a tag, ahead of the question. */
    internal fun prompt(screen: ScreenSnapshot): String = buildString {
        append("<screen app=\"").append(screen.appLabel.replace("\"", "'")).append('"')
        screen.url?.let { append(" url=\"").append(it.replace("\"", "%22")).append('"') }
        append(">\n")
        append(screen.text.replace("</screen>", "</ screen>"))
        append("\n</screen>")
    }

    const val MAX_TEXT = 6000
    private val MONEY_WORDS = listOf(
        "bank", "upi", "wallet", "paytm", "phonepe", "trading", "broker", "invest", "finance", "mutualfund", "zerodha", "groww",
    )
    private val MONEY_APPS = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.mobikwik_new",
        "com.dreamplug.androidapp",
        "com.paypal.android.p2pmobile",
    )
}
