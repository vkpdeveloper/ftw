package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dev Mode (Settings > Labs, full build): an AI agent on a computer with AI
 * agents on installs an app it builds without a tap from the person, tests
 * it with the usual agent tools, and reads its crashes and logs. The
 * computer's side is apps/desktop/src/main/mcp/devtools.ts.
 *
 * - `dev.install` (a stream, [DevInstall]): the APK, installed by the
 *   debugging lane when it is up, else by Android's installer, silently for
 *   an update and with CalmOS pressing Install for a first install.
 * - `dev.result`: how that install went, held up to 25 s until it is known.
 * - `dev.status`: test apps, the debugging lane, what installs can do.
 * - `dev.watch`: crash and freeze dialogs for one app while a run is on ([DevWatch]).
 * - `dev.adopt`: the app the computer just installed over the cable becomes a test app.
 *   `dev.install` and `dev.adopt` with `person: true` are the person's own, an
 *   APK dropped on the computer's phone screen window ([DROP_FEATURE]): they
 *   need no agent session, as there is no agent to Stop.
 * - `dev.shell`: one command through the debugging lane ([DevShell]), only
 *   those [DevShellPolicy] allows, and only on test apps.
 * - `dev.switch`: a test switch (dark mode, text size, ...) through the lane,
 *   or Restore of what CalmOS changed ([DevSwitches]).
 * - `dev.inspect`: the accessibility check on the screen, numbered as
 *   agent.screen numbers it ([DevInspector], [DevA11yChecks]).
 *
 * Works over every route the link uses (Wi-Fi, Tailscale, USB, relay); only
 * the debugging lane needs the phone on Wi-Fi. Per computer it is covered by
 * the AI agents switch.
 */
object DevMode {
    const val FEATURE = "dev"
    /** The phone takes dev.install and dev.adopt with `person: true`: an APK the person dropped on a computer's phone screen window, with no agent session. */
    const val DROP_FEATURE = "devDrop"
    const val INSTALL = "dev.install"
    const val STATUS = "dev.status"
    const val RESULT = "dev.result"
    const val WATCH = "dev.watch"
    const val ADOPT = "dev.adopt"
    const val SHELL = "dev.shell"
    const val FORGET = "dev.forget"
    const val DISPLAY = DevDisplay.REQUEST
    const val SWITCH = DevSwitches.REQUEST
    /** The accessibility check on the screen an agent's request acts on ([DevInspector.inspect]). */
    const val INSPECT = "dev.inspect"
    /** The phone answers [INSPECT]; listed with [FEATURE]. */
    const val INSPECT_FEATURE = "devInspect"
    val REQUESTS = setOf(STATUS, RESULT, WATCH, ADOPT, SHELL, FORGET, DISPLAY, SWITCH, INSPECT)

    internal const val OFF = "Dev Mode is off on the phone. Turn it on in Settings > Labs > Dev Mode."
    private const val MAX_WAIT_MS = 25_000L
    private const val MAX_SHELL_MS = 60_000L
    private const val ADOPT_MS = 120_000L

    fun enabled(context: Context): Boolean = BuildConfig.PHONE_SYNC_FULL && Prefs(context).devMode

    /** After Dev Mode or its debugging lane was switched: computers hear of it, and the lane starts or stops. */
    fun settingChanged(context: Context) {
        val app = context.applicationContext
        if (!enabled(app)) {
            DevWatch.stopAll()
            DevAutoConfirm.cancel()
            DevInspector.stop()
            DevRecorder.stop(app)
            // A recording's dialog still up starts nothing once answered.
            DevRecorder.dropAsk()
        }
        DevDisplay.settingChanged(app)
        DevShell.settingChanged(app)
        // Off with test switches on: they're put back.
        DevSwitches.settingChanged(app)
        Link.featuresChanged()
    }

    suspend fun handle(context: Context, connection: LinkConnection, type: String, m: JSONObject): JSONObject {
        if (!BuildConfig.PHONE_SYNC_FULL) throw LinkError.unsupported("This phone's CalmOS build has no Dev Mode")
        if (!enabled(context)) throw LinkError.denied(OFF)
        return when (type) {
            STATUS -> status(context, connection.fingerprint)
            RESULT -> DevInstall.result(m.optString("token"), m.optLong("waitMs", 20_000).coerceIn(0, MAX_WAIT_MS))
            WATCH -> {
                val pkg = m.optString("pkg").trim()
                if (!DevShellPolicy.isPackage(pkg)) throw LinkError.failed("Give a package name")
                val run = m.optString("run").trim().take(64)
                if (m.optBoolean("on")) {
                    asAgent(connection, m) {
                        DevWatch.start(context, connection.fingerprint, pkg, run)
                        JSONObject()
                    }
                } else {
                    JSONObject().put("events", DevWatch.stop(connection.fingerprint, pkg, run))
                }
            }
            // An app the person installed over the computer's cable (dropped on its phone screen window) has no agent behind it.
            ADOPT -> if (m.optBoolean("person")) adopt(context, m.optLong("since")) else asAgent(connection, m) { adopt(context, m.optLong("since")) }
            SHELL -> asAgent(connection, m) { allowed ->
                val raw = m.optJSONArray("argv") ?: throw LinkError.failed("Give the command as a list of words")
                val argv = (0 until raw.length()).map { raw.optString(it) }
                if (DevSwitchRules.isSwitchCommand(argv)) throw LinkError.denied(DevSwitchRules.USE_SWITCH)
                DevShell.command(context, argv, m.optLong("timeoutMs", MAX_SHELL_MS).coerceIn(1_000, MAX_SHELL_MS), allowed)
            }
            // An app the computer uninstalled over its cable stops being a test app, so a
            // later app with the same name (from a store, say) doesn't inherit the grant.
            FORGET -> asAgent(connection, m) {
                val pkg = m.optString("pkg").trim()
                if (!DevShellPolicy.isPackage(pkg)) throw LinkError.failed("Give a package name")
                if (isInstalled(context, pkg)) throw LinkError.failed("$pkg is still installed")
                removeTestApp(context, pkg)
                JSONObject()
            }
            // Putting switches back needs no live session: a run's finish may come after Stop, and it only undoes.
            SWITCH -> if (m.optBoolean("restore")) DevSwitches.handle(context, m) { true } else asAgent(connection, m) { allowed -> DevSwitches.handle(context, m, allowed) }
            // Reads like agent.screen, so it needs control on and a live session, and acts on the run's test display when it names one.
            INSPECT -> asAgent(connection, m) {
                if (!LinkControl.available(context)) throw LinkError.denied(LinkAgent.CONTROL_OFF)
                val service = PhoneControlService.running ?: throw LinkError.denied(LinkAgent.CONTROL_OFF)
                LinkAgent.calling(connection.fingerprint, AgentRules.name(m.optString("agent")), m) { DevInspector.inspect(context, service) }
            }
            // Closing needs no live session: a run's finish may come after its agent went.
            DISPLAY -> if (m.optString("op") == "close") {
                DevDisplay.handle(context, connection.fingerprint, DevDisplay.who(m.optString("agent"), m), m)
            } else {
                asAgent(connection, m) { DevDisplay.handle(context, connection.fingerprint, DevDisplay.who(m.optString("agent"), m), m) }
            }
            else -> throw LinkError.unsupported()
        }
    }

    /**
     * A request that acts runs only for an agent with a live session on this
     * computer, and ends as stopped when the person presses Stop, as agent.* do.
     */
    private suspend fun asAgent(connection: LinkConnection, m: JSONObject, block: suspend (allowed: () -> Boolean) -> JSONObject): JSONObject {
        val agent = AgentRules.name(m.optString("agent"))
        return LinkAgent.guarded(connection, agent) {
            // Bound to the session this request came in, so a new session after Stop doesn't let it go on.
            val allowed = LinkAgent.bound(connection, agent) ?: throw LinkError.failed(LinkAgent.NO_SESSION)
            block(allowed)
        }
    }

    private fun status(context: Context, fingerprint: String): JSONObject {
        val (state, why) = DevShell.state(context)
        return JSONObject()
            .put("on", true)
            .put("apps", JSONArray(Prefs(context).devApps.sorted()))
            .put("versions", versions(context, Prefs(context).devApps))
            .put("shell", JSONObject().put("state", state).put("why", why))
            .put("display", DevDisplay.status(context, fingerprint))
            .put("switches", DevSwitches.status(context))
            .put("silent", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            .put("canInstall", Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls())
            .put("sdk", Build.VERSION.SDK_INT)
    }

    /** Each installed test app's version, by package, so computers can say which build a run tests. */
    private fun versions(context: Context, apps: Set<String>): JSONObject {
        val out = JSONObject()
        for (pkg in apps.sorted()) {
            val (name, code) = versionOf(context, pkg) ?: continue
            out.put(pkg, JSONObject().put("versionName", name).put("versionCode", code))
        }
        return out
    }

    private val appsLock = Any()

    /** Changes the test apps as one step, so an install finishing and the person removing an app can't undo each other. */
    fun updateTestApps(context: Context, change: (Set<String>) -> Set<String>): Set<String> = synchronized(appsLock) {
        val prefs = Prefs(context)
        val next = change(prefs.devApps)
        if (next != prefs.devApps) prefs.devApps = next
        next
    }

    /** Adds [pkg] to the test apps. */
    fun addTestApp(context: Context, pkg: String) {
        if (!DevShellPolicy.isPackage(pkg) || pkg == context.packageName) return
        updateTestApps(context) { it + pkg }
    }

    fun removeTestApp(context: Context, pkg: String) {
        updateTestApps(context) { it - pkg }
    }

    internal fun isInstalled(context: Context, pkg: String): Boolean = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    /**
     * The app the computer just installed over its USB cable: installed or
     * updated in the last [ADOPT_MS] and since [since] (ms), with CalmOS as its
     * installer (the computer's `adb install -i`). It joins the test apps. An
     * app anything else installed, or one from earlier, never does.
     */
    private fun adopt(context: Context, since: Long): JSONObject {
        val pm = context.packageManager
        val now = System.currentTimeMillis()
        // [since] is the computer's clock; one that isn't within the window falls back to it.
        val from = if (since in (now - ADOPT_MS)..now) since else now - ADOPT_MS
        val info = installedPackages(pm)
            .filter { it.lastUpdateTime >= from && it.packageName != context.packageName && installerOf(pm, it.packageName) == context.packageName }
            .maxByOrNull { it.lastUpdateTime } ?: throw LinkError.failed("No app was installed for Dev Mode just now")
        addTestApp(context, info.packageName)
        return describe(pm, info)
    }

    internal fun describe(pm: PackageManager, info: PackageInfo): JSONObject = JSONObject()
        .put("pkg", info.packageName)
        .put("label", info.applicationInfo?.loadLabel(pm)?.toString().orEmpty())
        .put("versionName", info.versionName.orEmpty())
        .put("versionCode", versionCode(info))

    @Suppress("DEPRECATION")
    internal fun versionCode(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun installedPackages(pm: PackageManager): List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0)) else pm.getInstalledPackages(0)

    @Suppress("DEPRECATION")
    internal fun installerOf(pm: PackageManager, pkg: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) pm.getInstallSourceInfo(pkg).installingPackageName else pm.getInstallerPackageName(pkg)
    }.getOrNull()

    /** The installed app's versionName and versionCode, or null when it isn't installed. */
    @Suppress("DEPRECATION")
    internal fun versionOf(context: Context, pkg: String): Pair<String, Long>? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)) else pm.getPackageInfo(pkg, 0)
        info.versionName.orEmpty() to versionCode(info)
    }.getOrNull()

    /** The app's name as the launcher shows it, or its package. */
    internal fun labelOf(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
}
