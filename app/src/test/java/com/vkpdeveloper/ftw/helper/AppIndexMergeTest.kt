package com.vkpdeveloper.ftw.helper

import android.app.Application
import android.os.UserHandle
import com.vkpdeveloper.ftw.data.AppModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.Collator
import java.util.IdentityHashMap
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppIndexMergeTest {
    private val own = UserHandle.getUserHandleForUid(0)
    private val work = UserHandle.getUserHandleForUid(10 * 100_000)
    private val collator = Collator.getInstance(Locale.ENGLISH)

    private data class Installed(
        val pkg: String,
        val label: String,
        val user: UserHandle,
        val activity: String,
        val rename: String?,
    )

    private fun app(
        pkg: String,
        label: String,
        user: UserHandle = own,
        activity: String = "$pkg.Main",
        rename: String? = null,
    ) = Installed(pkg, label, user, activity, rename)

    private val settings = app("com.android.settings", "Settings", activity = "com.android.settings.Settings")
    private val phone = listOf(
        app("maps", "Maps"),
        app("chat", "Chat"),
        app("notes", "Notes", rename = "Diary"),
        settings,
        app("bank", "Bank"),
        app("chat", "Chat", user = work),
        app("mail", "Mail", user = work),
    )

    private fun fullBuild(installed: List<Installed>): List<IndexedApp> {
        val systemLabels = IdentityHashMap<AppModel, String>()
        val models = installed.sortedBy { it.user != own }.map { app ->
            val model = AppModel(app.rename ?: app.label, collator.getCollationKey(app.label), app.pkg, app.activity, user = app.user)
            if (app.rename != null) systemLabels[model] = app.label
            model
        }
        return AppIndex.inDrawerOrder(models, systemLabels).map { it.copy(aliasesCompact = listOf("alias${it.model.appPackage}")) }
    }

    private fun merge(before: List<Installed>, after: List<Installed>, vararg changed: String): List<IndexedApp>? =
        AppIndex.merge(fullBuild(before), changed.toSet(), fullBuild(after.filter { it.pkg in changed }))

    private fun seen(apps: List<IndexedApp>?) = apps?.map {
        listOf(
            it.model.appPackage, it.model.activityClassName, it.model.user, it.model.appLabel,
            it.systemLabel, it.normalizedLabel, it.originalLabel?.normalized, it.aliasesCompact,
        )
    }

    private fun assertLikeFullBuild(before: List<Installed>, after: List<Installed>, vararg changed: String) {
        val merged = merge(before, after, *changed)
        assertNotNull(merged)
        assertEquals(seen(fullBuild(after)), seen(merged))
    }

    @Test
    fun `installs, removals and new names land where a full build puts them`() {
        assertLikeFullBuild(phone, phone + app("camera", "Camera"), "camera")
        assertLikeFullBuild(phone, phone.filter { it.pkg != "maps" }, "maps")
        assertLikeFullBuild(phone, phone.map { if (it.pkg == "bank") it.copy(label = "Zebra Bank") else it }, "bank")
        assertLikeFullBuild(phone, phone + app("maps", "Transit", activity = "maps.Transit"), "maps")
        assertLikeFullBuild(phone, phone.filter { it.pkg != "bank" } + app("camera", "Camera"), "bank", "camera", "chat")
    }

    @Test
    fun `a renamed app keeps both names and sorts by its own`() {
        val updated = phone.map { if (it.pkg == "notes") it.copy(label = "Writer") else it }
        assertLikeFullBuild(phone, updated, "notes")
    }

    @Test
    fun `each profile keeps its own copy`() {
        assertLikeFullBuild(phone, phone + app("maps", "Maps", user = work), "maps")
        assertLikeFullBuild(phone, phone.filterNot { it.pkg == "chat" && it.user == own }, "chat")
    }

    @Test
    fun `a second settings entry still collapses into one`() {
        val homepage = settings.copy(activity = "com.android.settings.homepage.SettingsHomepageActivity")
        assertLikeFullBuild(phone, phone + homepage, settings.pkg)
    }

    @Test
    fun `an app that looks the same leaves the index alone`() {
        val current = fullBuild(phone)
        val reread = fullBuild(phone.filter { it.pkg == "chat" || it.pkg == "notes" })
        assertSame(current, AppIndex.merge(current, setOf("chat", "notes", "no.launcher.icon"), reread))
    }

    @Test
    fun `a name another app already has needs a full build, since only Android knows their order`() {
        val twoMaps = phone + app("other.maps", "Maps")
        assertNull(merge(phone, twoMaps, "other.maps"))
        assertLikeFullBuild(twoMaps, phone, "other.maps")
        assertLikeFullBuild(twoMaps, twoMaps + app("camera", "Camera"), "camera")
    }
}
