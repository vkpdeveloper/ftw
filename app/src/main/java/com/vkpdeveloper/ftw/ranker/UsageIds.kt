package com.vkpdeveloper.ftw.ranker

import android.os.UserHandle
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.links.LinkController

/**
 * The one id each result learns under, wherever it is opened from: drawer,
 * home, Essentials or the assistant. Apps carry their profile, so a work
 * WhatsApp learns apart from the personal one.
 */
object UsageIds {
    private const val APP = "app:"
    private const val CONTACT = "contact:"

    /** `app:<package>|<profile number>`. UserHandle's hash is its profile number. */
    fun app(packageName: String, user: UserHandle): String = app(packageName, user.hashCode())

    fun app(packageName: String, userId: Int): String = "$APP$packageName|$userId"

    /** Formatting aside, one number is one contact: "+91 98765-43210" and "+919876543210" match. */
    fun contact(phoneNumber: String): String = CONTACT + phoneNumber.filter { it.isDigit() || it == '+' }

    fun link(linkId: String): String = LinkController.essentialKey(linkId)

    /** The package an app id belongs to, or null for any other id. */
    fun packageOf(id: String): String? =
        if (id.startsWith(APP)) id.removePrefix(APP).substringBeforeLast('|') else null

    /**
     * An id the old ranker stored, in today's form: `app:<pkg>|UserHandle{0}`
     * becomes `app:<pkg>|0`. Smart results (calculator, ...) never ranked, so
     * they are dropped.
     */
    fun fromLegacy(id: String): String? {
        if (id.startsWith("smart:")) return null
        if (id.startsWith(CONTACT)) return contact(id.removePrefix(CONTACT))
        if (!id.startsWith(APP)) return id
        val rest = id.removePrefix(APP)
        val pkg = rest.substringBefore('|')
        val user = rest.substringAfter('|', "").filter { it.isDigit() }.toIntOrNull() ?: 0
        return app(pkg, user)
    }
}

fun SearchResult.usageId(): String? = when (this) {
    is SearchResult.App -> UsageIds.app(appPackage, user)
    is SearchResult.Contact -> UsageIds.contact(phoneNumber)
    is SearchResult.Link -> UsageIds.link(link.id)
    is SearchResult.Shortcut -> shortcut.key
    is SearchResult.Settings -> "setting:$settingsLabel"
    is SearchResult.SystemCommand -> "command:$id"
    is SearchResult.AppAction -> "action:$packageName/$title"
    else -> null
}
