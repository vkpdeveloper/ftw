package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.net.Uri
import android.os.Build
import android.os.Process
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.link.AgentAppCapabilities.Capability
import com.vkpdeveloper.ftw.link.AgentAppCapabilities.Tag
import com.vkpdeveloper.ftw.link.AgentAppRecipes.Launch
import com.vkpdeveloper.ftw.link.AgentAppRecipes.Param
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap

/**
 * App actions (full build, act "appActions"): the jobs an app can be started
 * on directly, so an agent skips the taps that would get there.
 * `agent.actions` lists them for a few apps; the `app_action` action starts
 * one. Three kinds:
 *
 *  - `recipe` ([AgentAppRecipes]): jobs CalmOS knows, with their details filled in.
 *  - `shortcut`: the app's own launcher shortcuts (needs CalmOS as the home app). They take no details.
 *  - `capability` ([AgentAppCapabilities]): App Actions from the app's shortcuts.xml,
 *    `unverified` until one has started here.
 *
 * Payment and banking apps, apps behind App lock and apps Deep mode blocks
 * stay out of reach; shortcuts whose words pay, buy or install are left out.
 * Every intent goes to the app named and nowhere else.
 */
internal object AgentAppActions {
    const val REQUEST = "agent.actions"
    const val ACT = "appActions"
    const val ACTION = "app_action"
    const val MAX_APPS = 5
    private const val MAX_SHORTCUTS = 15
    private const val MAX_TAGS = 2_000
    private const val SHORTCUT_PREFIX = "s."
    private const val MAX_ID = 300
    private const val HOME = "Make CalmOS your home app to use its shortcuts"
    private const val PREFS = "agent_app_actions"
    private const val WORKED = "worked"

    /** Each app's capabilities, read once per version. */
    private class Read(val updated: Long, val capabilities: List<Capability>)
    private val read = ConcurrentHashMap<String, Read>()

    // ---- agent.actions -----------------------------------------------------------

    fun list(context: Context, m: JSONObject): JSONObject {
        AgentScreen.ensureAwake(context)
        val pkgs = m.optJSONArray("pkgs")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty().filter { it.isNotEmpty() }.distinct()
        if (pkgs.isEmpty()) throw LinkError.failed("Say which apps: pkgs")
        if (pkgs.size > MAX_APPS) throw LinkError.failed("At most $MAX_APPS apps at once")
        val query = m.optString("query").trim().lowercase()
        val apps = JSONArray()
        for (pkg in pkgs) apps.put(app(context, pkg, query))
        return JSONObject().put("apps", apps)
    }

    private fun app(context: Context, pkg: String, query: String): JSONObject {
        val out = JSONObject().put("pkg", pkg)
        if (!installed(context, pkg)) return out.put("missing", true)
        out.put("app", AgentScreen.appLabel(context, pkg))
        val refused = runCatching { allowed(context, pkg) }.exceptionOrNull()
        if (refused != null) return out.put("allowed", false).put("why", refused.message)
        val actions = JSONArray()
        fun add(json: JSONObject) {
            if (query.isEmpty() || json.optString("label").lowercase().contains(query) || json.optString("id").lowercase().contains(query)) actions.put(json)
        }
        for (recipe in recipes(context, pkg)) add(entry(recipe.id, recipe.label, "recipe", recipe.params))
        val shortcuts = shortcuts(context, pkg)
        if (shortcuts == null) out.put("shortcuts", "home") else shortcuts.forEach { add(entry(SHORTCUT_PREFIX + it.first, it.second, "shortcut", emptyList())) }
        val worked = worked(context)
        for (cap in capabilities(context, pkg)) {
            add(entry(cap.id, cap.label, "capability", cap.params).apply { if ("$pkg|${cap.name}" !in worked) put("unverified", true) })
        }
        return out.put("actions", actions)
    }

    private fun entry(id: String, label: String, kind: String, params: List<Param>): JSONObject {
        val json = JSONObject().put("id", id).put("label", label).put("kind", kind)
        if (params.isNotEmpty()) {
            json.put("params", JSONArray(params.map { p -> JSONObject().put("name", p.name).put("about", p.about).put("required", p.required) }))
        }
        return json
    }

    /** How many actions [pkg] has, for `open`'s answer; 0 when it has none or can't be read. */
    fun count(context: Context, pkg: String): Int = runCatching {
        if (runCatching { allowed(context, pkg) }.isFailure) return 0
        recipes(context, pkg).size + (shortcuts(context, pkg)?.size ?: 0) + capabilities(context, pkg).size
    }.getOrDefault(0)

    // ---- app_action --------------------------------------------------------------

    /**
     * Starts the action `id` of the app `pkg` with `params`; [live] runs just
     * before, to refuse it when the agent's session ended meanwhile.
     */
    fun start(context: Context, m: JSONObject, live: () -> Unit): AgentDo.Started {
        val pkg = m.optString("pkg").trim()
        if (pkg.isEmpty()) throw LinkError.failed("Say which app: pkg")
        val id = actionId(m)
        if (id.isEmpty() || id.length > MAX_ID) throw LinkError.failed("Say which action: id, from agent.actions")
        if (!installed(context, pkg)) throw LinkError.notFound("That app isn't on the phone")
        allowed(context, pkg)
        val values = values(m.opt("params"))
        val label = AgentScreen.appLabel(context, pkg)
        when {
            id.startsWith(SHORTCUT_PREFIX) -> {
                if (values.isNotEmpty()) throw LinkError.failed("A shortcut takes no params")
                shortcut(context, pkg, id.removePrefix(SHORTCUT_PREFIX), live)
            }
            id.startsWith(AgentAppRecipes.ID_PREFIX) -> {
                val name = id.removePrefix(AgentAppRecipes.ID_PREFIX)
                val recipe = recipes(context, pkg).firstOrNull { it.name == name } ?: throw unknown(pkg, label)
                go(context, recipe.build(AgentAppRecipes.check(recipe.params, values), pkg), pkg, label, live)
            }
            id.startsWith(AgentAppCapabilities.ID_PREFIX) -> {
                val name = id.removePrefix(AgentAppCapabilities.ID_PREFIX)
                val cap = capabilities(context, pkg).firstOrNull { it.name == name } ?: throw unknown(pkg, label)
                go(context, AgentAppCapabilities.launch(cap, AgentAppRecipes.check(cap.params, values)), pkg, label, live)
                remember(context, "$pkg|$name")
            }
            else -> throw unknown(pkg, label)
        }
        return AgentDo.Started(pkg, label, chooser = false)
    }

    /**
     * The action's id: `action_id`, since a request's own number travels as `id`
     * and replaced the action's there. A batch step from an older computer still
     * carries it as `id`, as text; the request number is a number, never taken.
     */
    fun actionId(m: JSONObject): String =
        m.optString("action_id").trim().ifEmpty { (m.opt("id") as? String)?.trim().orEmpty() }

    private fun unknown(pkg: String, label: String) = LinkError.notFound("$label has no such action. List them again for $pkg.")

    /** `params`: an object of names to text (numbers and true or false taken as text). */
    private fun values(raw: Any?): Map<String, String> {
        if (raw == null || raw == JSONObject.NULL) return emptyMap()
        val obj = raw as? JSONObject ?: throw LinkError.failed("params is an object of names to values")
        val out = LinkedHashMap<String, String>()
        for (key in obj.keys()) {
            when (val v = obj.opt(key)) {
                null, JSONObject.NULL -> Unit
                is String -> out[key] = v
                is Number, is Boolean -> out[key] = v.toString()
                else -> throw LinkError.failed("$key should be text")
            }
        }
        return out
    }

    private fun go(context: Context, launch: Launch, pkg: String, label: String, live: () -> Unit) {
        // Never another app's: what is started is the app the agent named.
        if (launch.pkg != null && launch.pkg != pkg) throw LinkError.failed("That action belongs to another app")
        val intent = intent(launch, pkg)
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val default = runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
        if (default?.activityInfo?.packageName != pkg) {
            // Not a default handler (often an app's own screen): started by name, as long as it is the app's.
            @Suppress("DEPRECATION")
            val any = runCatching { pm.resolveActivity(intent, 0) }.getOrNull()?.activityInfo
                ?: throw LinkError.failed("$label doesn't take that action")
            if (any.packageName != pkg) throw LinkError.failed("$label doesn't take that action")
            intent.setClassName(any.packageName, any.name)
        }
        live()
        LinkApps.start(context, intent)
    }

    private fun intent(launch: Launch, pkg: String): Intent {
        val intent = Intent(launch.action)
        val data = launch.data?.let(Uri::parse)
        when {
            data != null && launch.type != null -> intent.setDataAndType(data, launch.type)
            data != null -> intent.data = data
            launch.type != null -> intent.type = launch.type
        }
        if (launch.action == AgentAppRecipes.VIEW && data?.scheme in setOf("http", "https")) intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.setPackage(pkg)
        launch.cls?.let { intent.setClassName(pkg, it) }
        for ((key, value) in launch.extras) {
            when (value) {
                is String -> intent.putExtra(key, value)
                is Long -> intent.putExtra(key, value)
                is Int -> intent.putExtra(key, value)
                is Boolean -> intent.putExtra(key, value)
                else -> intent.putExtra(key, value.toString())
            }
        }
        return intent
    }

    private fun allowed(context: Context, pkg: String) {
        AgentScreen.ensureAllowedApp(context, pkg)
        if (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg)) throw LinkError.denied("Deep mode is on")
    }

    private fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    // ---- recipes -----------------------------------------------------------------

    private fun recipes(context: Context, pkg: String): List<AgentAppRecipes.Recipe> = AgentAppRecipes.forApp(pkg) { probe ->
        @Suppress("DEPRECATION")
        runCatching { context.packageManager.resolveActivity(intent(probe, pkg), PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()?.activityInfo?.packageName == pkg
    }

    // ---- shortcuts ---------------------------------------------------------------

    /** [pkg]'s enabled shortcuts as id and label, best first; null without the home app's access to them. */
    private fun shortcuts(context: Context, pkg: String): List<Pair<String, String>>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return emptyList()
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return null
        if (!runCatching { launcher.hasShortcutHostPermission() }.getOrDefault(false)) return null
        val found = query(launcher, pkg, null)
        return found.filter { it.isEnabled }
            .sortedWith(compareBy<ShortcutInfo> { if (it.isDynamic) 0 else 1 }.thenBy { it.rank })
            .mapNotNull { s -> label(s)?.let { s.id to it } }
            .filter { (id, label) -> AgentRules.pressStep(pkg, listOf(label), listOf(id)) == null }
            .distinctBy { it.first }
            .take(MAX_SHORTCUTS)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun label(s: ShortcutInfo): String? = AgentRules.clean(s.shortLabel ?: s.longLabel, 80)

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun query(launcher: LauncherApps, pkg: String, id: String?): List<ShortcutInfo> {
        val query = LauncherApps.ShortcutQuery()
            .setPackage(pkg)
            .setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            )
        if (id != null) query.setShortcutIds(listOf(id))
        return runCatching { launcher.getShortcuts(query, Process.myUserHandle()) }.getOrNull().orEmpty()
    }

    private fun shortcut(context: Context, pkg: String, id: String, live: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) throw LinkError.unsupported("App shortcuts need Android 7.1 or newer")
        val launcher = context.getSystemService(LauncherApps::class.java) ?: throw LinkError.unsupported(HOME)
        if (!runCatching { launcher.hasShortcutHostPermission() }.getOrDefault(false)) throw LinkError.denied(HOME)
        val shortcut = query(launcher, pkg, id).firstOrNull { it.id == id && it.isEnabled }
            ?: throw LinkError.notFound("${AgentScreen.appLabel(context, pkg)} has no such shortcut now. List them again.")
        val words = label(shortcut)
        if (words == null || AgentRules.pressStep(pkg, listOf(words), listOf(id)) != null) throw LinkError.denied("That shortcut is the person's to use")
        live()
        try {
            launcher.startShortcut(pkg, id, null, null, Process.myUserHandle())
        } catch (e: Exception) {
            throw LinkError.failed("Android did not start the shortcut")
        }
    }

    // ---- capabilities ------------------------------------------------------------

    private fun capabilities(context: Context, pkg: String): List<Capability> {
        val pm = context.packageManager
        val updated = runCatching { pm.getPackageInfo(pkg, 0).lastUpdateTime }.getOrNull() ?: return emptyList()
        read[pkg]?.takeIf { it.updated == updated }?.let { return it.capabilities }
        val caps = runCatching { readCapabilities(context, pkg) }.getOrDefault(emptyList())
        read[pkg] = Read(updated, caps)
        return caps
    }

    /** The capabilities in the shortcuts.xml that [pkg]'s launcher activities point to. */
    private fun readCapabilities(context: Context, pkg: String): List<Capability> {
        val pm = context.packageManager
        val launcher = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val res = pm.getResourcesForApplication(pkg)
        val out = LinkedHashMap<String, Capability>()
        for (activity in launcher.getActivityList(pkg, Process.myUserHandle())) {
            val info = runCatching { pm.getActivityInfo(activity.componentName, PackageManager.GET_META_DATA) }.getOrNull() ?: continue
            val xml = info.metaData?.getInt("android.app.shortcuts", 0) ?: 0
            if (xml == 0) continue
            val root = runCatching {
                val parser = res.getXml(xml)
                try {
                    tree(parser, res)
                } finally {
                    parser.close()
                }
            }.getOrNull() ?: continue
            for (cap in AgentAppCapabilities.parse(root, pkg)) out.putIfAbsent(cap.name, cap)
        }
        return out.values.toList()
    }

    private class Builder(val name: String, val attrs: Map<String, String>) {
        val children = ArrayList<Tag>()
        fun build() = Tag(name, attrs, children)
    }

    /** The XML as [Tag]s, references in attributes read as their text; null when it is too large. */
    private fun tree(parser: XmlResourceParser, res: Resources): Tag? {
        val stack = ArrayList<Builder>()
        var root: Tag? = null
        var tags = 0
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    if (++tags > MAX_TAGS) return null
                    val attrs = HashMap<String, String>()
                    for (i in 0 until parser.attributeCount) {
                        val name = parser.getAttributeName(i) ?: continue
                        val ref = parser.getAttributeResourceValue(i, 0)
                        val value = if (ref != 0) runCatching { res.getString(ref) }.getOrNull() else parser.getAttributeValue(i)
                        if (value != null) attrs[name] = value
                    }
                    stack += Builder(parser.name, attrs)
                }
                XmlPullParser.END_TAG -> {
                    if (stack.isEmpty()) return root
                    val done = stack.removeAt(stack.lastIndex).build()
                    if (stack.isEmpty()) root = done else stack.last().children += done
                }
                XmlPullParser.END_DOCUMENT -> return root
            }
        }
    }

    private fun worked(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(WORKED, emptySet()).orEmpty()

    /** A capability that started here: listed without `unverified` from now on. */
    private fun remember(context: Context, key: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = worked(context)
        if (key in now) return
        prefs.edit().putStringSet(WORKED, (now + key).toSet()).apply()
    }
}
