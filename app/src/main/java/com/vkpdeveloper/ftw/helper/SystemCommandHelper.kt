package com.vkpdeveloper.ftw.helper

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.Settings
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability

/**
 * System commands surfaced through the drawer search.
 *
 * Most "view-controlling" actions (lock, screenshot, recents, notification
 * shade, quick settings, home, back, power menu) are routed to
 * [MyAccessibilityService] via a broadcast — that's the only API surface
 * that lets a third-party app trigger them.
 *
 * Settings-panel commands (Wi-Fi, Bluetooth, Internet) use Android's
 * lightweight [Settings.Panel] intents on API 29+ and fall back to the
 * full settings page on older releases.
 *
 * Torch toggling uses [CameraManager.setTorchMode]; no permission required.
 * DND toggling needs notification-policy access — the user is bounced to
 * settings the first time they try to use it.
 */
object SystemCommandHelper {

    const val BROADCAST_ACTION = "com.vkpdeveloper.ftw.PERFORM_GLOBAL_ACTION"
    const val EXTRA_GLOBAL_ACTION = "global_action"

    // Stable ids — used for click dispatch, ranking, and the AI tool
    // allowlist, so they are part of this object's API.
    const val ID_LOCK = "lock"
    const val ID_SCREENSHOT = "screenshot"
    const val ID_POWER = "power_menu"
    const val ID_RECENTS = "recents"
    const val ID_NOTIFICATIONS = "notifications"
    const val ID_QUICK_SETTINGS = "quick_settings"
    const val ID_HOME = "home"
    const val ID_BACK = "back"
    const val ID_TORCH = "torch_toggle"
    const val ID_DND_ON = "dnd_on"
    const val ID_DND_OFF = "dnd_off"
    const val ID_WIFI_PANEL = "wifi_panel"
    const val ID_BT_PANEL = "bluetooth_panel"
    const val ID_INTERNET_PANEL = "internet_panel"
    const val ID_VOLUME_PANEL = "volume_panel"
    const val ID_COMPUTER_REMOTE = "computer_remote"
    const val ID_DEEP_MODE_ON = "deep_mode_on"
    const val ID_DEEP_MODE_OFF = "deep_mode_off"

    private data class Spec(
        val id: String,
        val title: String,
        val subtitle: String,
        val keywords: List<String>,
        val available: (Context) -> Boolean = { true },
    ) {
        // Normalized once; search runs on every keystroke.
        val matchTexts: List<SearchMatcher.Prepared> by lazy {
            (listOf(title) + keywords).map { SearchMatcher.Prepared(it) }
        }
    }

    private val specs: List<Spec> = listOf(
        Spec(ID_LOCK, "Lock screen", "Lock the device",
            listOf("lock", "lock screen", "sleep")),
        Spec(ID_SCREENSHOT, "Screenshot", "Take a screenshot",
            listOf("screenshot", "screen shot", "capture", "snap"),
            available = { Build.VERSION.SDK_INT >= Build.VERSION_CODES.P }),
        Spec(ID_POWER, "Power menu", "Show the power dialog",
            listOf("power", "power menu", "shutdown", "restart", "reboot", "power off")),
        Spec(ID_RECENTS, "Recent apps", "Open the recents tray",
            listOf("recents", "recent apps", "switcher", "app switcher", "tasks")),
        Spec(ID_NOTIFICATIONS, "Notifications", "Pull down the notification shade",
            listOf("notifications", "notification shade", "notif", "shade", "drop down")),
        Spec(ID_QUICK_SETTINGS, "Quick settings", "Pull down quick settings",
            listOf("quick settings", "qs", "tiles", "controls")),
        Spec(ID_HOME, "Home", "Go to home screen",
            listOf("home", "go home")),
        Spec(ID_BACK, "Back", "Press back",
            listOf("back", "back button")),
        Spec(ID_TORCH, "Toggle torch", "Turn the flashlight on or off",
            listOf("torch", "flashlight", "flash", "light")),
        Spec(ID_DND_ON, "Do not disturb on", "Silence interruptions",
            listOf("dnd on", "do not disturb", "silence", "mute notifications")),
        Spec(ID_DND_OFF, "Do not disturb off", "Resume interruptions",
            listOf("dnd off", "disable dnd", "unmute")),
        Spec(ID_WIFI_PANEL, "Wi-Fi", "Open Wi-Fi panel",
            listOf("wifi", "wi-fi", "wireless", "internet")),
        Spec(ID_BT_PANEL, "Bluetooth", "Open Bluetooth panel",
            listOf("bluetooth", "bt", "earbuds", "headphones")),
        Spec(ID_INTERNET_PANEL, "Internet", "Open Internet panel",
            listOf("internet", "data", "mobile", "cellular"),
            available = { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }),
        Spec(ID_VOLUME_PANEL, "Volume", "Show volume controls",
            listOf("volume", "audio", "sound")),
        Spec(ID_COMPUTER_REMOTE, "Computer remote", "Media, volume, slides and lock on your computer",
            listOf("remote", "computer remote", "slides", "presentation", "clicker", "mac", "pc", "laptop"),
            available = { com.vkpdeveloper.ftw.data.Prefs(it).companionEnabled }),
        Spec(ID_DEEP_MODE_ON, "Enable deep mode", "Do Not Disturb on, social apps blocked",
            listOf("deep mode", "deep work", "focus", "enable deep mode", "deep mode on"),
            available = { !DeepModeManager.isActive(it) }),
        Spec(ID_DEEP_MODE_OFF, "Disable deep mode", "Back to normal",
            listOf("deep mode off", "disable deep mode", "stop deep mode", "exit deep mode"),
            available = { DeepModeManager.isActive(it) }),
    )

    fun search(context: Context, query: String): List<SearchResult.SystemCommand> = searchScored(context, query).map { it.first }

    /**
     * Commands matching [query] by title or keyword, each with the score
     * drawer search ranks it by: a keyword match counts no higher than a
     * word start (see [SearchMatcher.scoreWithKeywords]).
     */
    fun searchScored(context: Context, query: String): List<Pair<SearchResult.SystemCommand, Int>> {
        val q = SearchMatcher.Prepared(query)
        if (q.normalized.isBlank()) return emptyList()
        return specs
            .asSequence()
            .filter { it.available(context) }
            .mapNotNull { spec ->
                val score = SearchMatcher.scoreWithKeywords(q, spec.matchTexts.first(), spec.matchTexts.drop(1))
                if (score == 0) null else spec to score
            }
            .sortedByDescending { it.second }
            .take(4)
            .map { (spec, score) ->
                SearchResult.SystemCommand(
                    id = spec.id,
                    title = spec.title,
                    subtitle = spec.subtitle,
                    keywords = spec.keywords,
                ) to score
            }
            .toList()
    }

    /**
     * The grant [id] still needs before [perform] can run it, or null. Search
     * explains it first; [perform] itself still falls back to the settings
     * page for callers that don't.
     */
    fun missingCapability(context: Context, id: String): Capability? = when (id) {
        ID_LOCK, ID_SCREENSHOT, ID_POWER, ID_RECENTS, ID_NOTIFICATIONS, ID_QUICK_SETTINGS, ID_HOME, ID_BACK ->
            Capability.ACCESSIBILITY.takeUnless { isAccessServiceEnabled(context) }
        ID_DND_ON, ID_DND_OFF, ID_DEEP_MODE_ON -> Capability.DND_ACCESS.takeUnless { PermissionStatus.isDndAccessGranted(context) }
        else -> null
    }

    /**
     * Returns true if the action could be initiated. False is non-fatal —
     * the caller should still close the drawer because some commands
     * (e.g. torch, DND) complete inline without launching anything.
     */
    fun perform(context: Context, id: String): Boolean = try {
        when (id) {
            ID_LOCK -> dispatchGlobal(context, AccessibilityAction.LOCK)
            ID_SCREENSHOT -> dispatchGlobal(context, AccessibilityAction.SCREENSHOT)
            ID_POWER -> dispatchGlobal(context, AccessibilityAction.POWER_DIALOG)
            ID_RECENTS -> dispatchGlobal(context, AccessibilityAction.RECENTS)
            ID_NOTIFICATIONS -> dispatchGlobal(context, AccessibilityAction.NOTIFICATIONS)
            ID_QUICK_SETTINGS -> dispatchGlobal(context, AccessibilityAction.QUICK_SETTINGS)
            ID_HOME -> dispatchGlobal(context, AccessibilityAction.HOME)
            ID_BACK -> dispatchGlobal(context, AccessibilityAction.BACK)
            ID_TORCH -> toggleTorch(context)
            ID_DND_ON -> setDnd(context, true)
            ID_DND_OFF -> setDnd(context, false)
            ID_WIFI_PANEL -> openPanel(context, panelOrSettings(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS))
            ID_BT_PANEL -> openPanel(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            ID_INTERNET_PANEL -> openPanel(context, Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            ID_VOLUME_PANEL -> openPanel(context, panelOrSettings(Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS))
            ID_COMPUTER_REMOTE -> com.vkpdeveloper.ftw.link.RemoteActivity.open(context)
            ID_DEEP_MODE_ON -> true // handled by caller to show the start sheet
            ID_DEEP_MODE_OFF -> true // handled by caller to show description dialog
            else -> false
        }
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }

    fun lockScreen(context: Context): Boolean =
        dispatchGlobal(context, AccessibilityAction.LOCK)

    /** Convenience to know whether the dispatch leaves the launcher visually. */
    fun launchesExternalUi(id: String): Boolean = id in setOf(
        ID_RECENTS, ID_NOTIFICATIONS, ID_QUICK_SETTINGS, ID_POWER,
        ID_WIFI_PANEL, ID_BT_PANEL, ID_INTERNET_PANEL, ID_VOLUME_PANEL,
    )

    // ─── Mechanisms ────────────────────────────────────────────────────────

    private fun panelOrSettings(panelAction: String, fallbackAction: String): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(panelAction)
        } else {
            Intent(fallbackAction)
        }
    }

    private fun openPanel(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            // last-ditch: top-level Settings
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun toggleTorch(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id)
                    .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            // We don't track torch state — just toggle by trying ON and falling
            // back to OFF if the camera is already busy.
            val newState = !torchState
            cm.setTorchMode(cameraId, newState)
            torchState = newState
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun setDnd(context: Context, on: Boolean): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !nm.isNotificationPolicyAccessGranted) {
            // Bounce to the policy access screen the first time. The user can
            // grant permission then re-issue the command.
            try {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
            return false
        }
        val filter = if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                     else NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(filter)
        return true
    }

    // Best-effort cached torch state. Survives toggle but resets on process death.
    @Volatile private var torchState: Boolean = false

    private fun dispatchGlobal(context: Context, action: AccessibilityAction): Boolean {
        if (!isAccessServiceEnabled(context)) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
            return false
        }
        val intent = Intent(BROADCAST_ACTION).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_GLOBAL_ACTION, action.code)
        }
        context.sendBroadcast(intent)
        return true
    }

    enum class AccessibilityAction(val code: Int) {
        BACK(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK),
        HOME(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME),
        RECENTS(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS),
        NOTIFICATIONS(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS),
        QUICK_SETTINGS(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS),
        POWER_DIALOG(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG),
        LOCK(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN),
        SCREENSHOT(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT),
    }
}
