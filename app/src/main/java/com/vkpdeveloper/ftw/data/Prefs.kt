package com.vkpdeveloper.ftw.data

import android.content.Context
import android.content.SharedPreferences
import android.view.Gravity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import com.vkpdeveloper.ftw.ai.AiMode
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.config.SearchConfig

class Prefs(context: Context) {
    private val PREFS_FILENAME = "com.vkpdeveloper.ftw"
    private val RETIRED_HIDDEN_APP_KEYS = listOf("HIDDEN_APPS", "HIDDEN_APPS_UPDATED", "FIRST_HIDE")

    private val FIRST_OPEN = "FIRST_OPEN"
    private val FIRST_OPEN_TIME = "FIRST_OPEN_TIME"
    private val FIRST_SETTINGS_OPEN = "FIRST_SETTINGS_OPEN"
    private val HOME_TOUR_STEP = "HOME_TOUR_STEP"
    private val USAGE_QUESTION_ASKED = "USAGE_QUESTION_ASKED"
    private val CAPTURE_TIP_SHOWN = "CAPTURE_TIP_SHOWN"
    private val PERMISSION_ASKED_AT_PREFIX = "PERMISSION_ASKED_AT_"
    private val LOCK_MODE = "LOCK_MODE"
    private val HOME_APPS_NUM = "HOME_APPS_NUM"
    private val AUTO_SHOW_KEYBOARD = "AUTO_SHOW_KEYBOARD"
    private val NOW_PLAYING = "NOW_PLAYING"
    private val WIDGETS_LAB = "WIDGETS_LAB"
    private val EVENT_LINE = "EVENT_LINE"
    private val ORDERS_LINE = "ORDERS_LINE"
    private val LIVE_LINE = "LIVE_LINE"
    private val HOME_LINE_NOT_NOW = "HOME_LINE_NOT_NOW"
    private val DAILY_WALLPAPER = "DAILY_WALLPAPER"
    private val DAILY_WALLPAPER_URL = "DAILY_WALLPAPER_URL"
    private val HOME_ALIGNMENT = "HOME_ALIGNMENT"
    private val HOME_BOTTOM_ALIGNMENT = "HOME_BOTTOM_ALIGNMENT"
    private val HIDE_HOME_APPS = "HIDE_HOME_APPS"
    private val HOME_CONTENT = "HOME_CONTENT"
    private val DOCK_MODE = "DOCK_MODE"
    private val HOME_TIME_LINE = "HOME_TIME_LINE"
    private val DOUBLE_TAP_LOCK_HINT_SHOWN = "DOUBLE_TAP_LOCK_HINT_SHOWN"
    private val APP_LABEL_ALIGNMENT = "APP_LABEL_ALIGNMENT"
    private val STATUS_BAR = "STATUS_BAR"
    private val DATE_TIME_VISIBILITY = "DATE_TIME_VISIBILITY"
    private val SHOW_HINT_COUNTER = "SHOW_HINT_COUNTER"
    private val APP_THEME = "APP_THEME"
    private val ABOUT_CLICKED = "ABOUT_CLICKED"
    private val SWIPE_DOWN_ACTION = "SWIPE_DOWN_ACTION"
    private val TEXT_SIZE_SCALE = "TEXT_SIZE_SCALE"
    private val APP_FONT = "APP_FONT"
    private val APP_INK = "APP_INK"
    private val APP_STYLE = "APP_STYLE"
    private val GLASS_BLUR = "GLASS_BLUR"
    private val APP_CURRENCY = "APP_CURRENCY"
    private val APP_CURRENCY_SETTLED = "APP_CURRENCY_SETTLED"
    private val APP_ALIASES = "APP_ALIASES"
    private val SAVED_LINKS = "SAVED_LINKS"
    private val HIDE_SET_DEFAULT_LAUNCHER = "HIDE_SET_DEFAULT_LAUNCHER"
    private val SCREEN_TIME_ENABLED = "SCREEN_TIME_ENABLED"
    private val SCREEN_TIME_LAST_UPDATED = "SCREEN_TIME_LAST_UPDATED"
    private val LAUNCHER_RESTART_TIMESTAMP = "LAUNCHER_RECREATE_TIMESTAMP"
    private val EXCHANGE_RATES_JSON = "EXCHANGE_RATES_JSON"
    private val EXCHANGE_RATES_LAST_UPDATED = "EXCHANGE_RATES_LAST_UPDATED"
    private val CONFIG_FILE_LAST_MODIFIED = "CONFIG_FILE_LAST_MODIFIED"
    private val CONFIG_FILE_ROOT_URI = "CONFIG_FILE_ROOT_URI"
    private val BUDGET_FILE_LAST_MODIFIED = "BUDGET_FILE_LAST_MODIFIED"
    private val BUDGET_FILE_ROOT_URI = "BUDGET_FILE_ROOT_URI"
    private val HABIT_FILE_LAST_MODIFIED = "HABIT_FILE_LAST_MODIFIED"
    private val HABIT_FILE_ROOT_URI = "HABIT_FILE_ROOT_URI"
    private val URL_TITLE_CACHE = "URL_TITLE_CACHE"
    private val MONEY_LOG_DIRECTORY_URI = "MONEY_LOG_DIRECTORY_URI"
    private val PENDING_MONEY_TRANSACTIONS_JSON = "PENDING_MONEY_TRANSACTIONS_JSON"
    private val PROCESSED_MONEY_TRANSACTIONS_JSON = "PROCESSED_MONEY_TRANSACTIONS_JSON"
    private val LAST_MONEY_RECONCILIATION_DATE = "LAST_MONEY_RECONCILIATION_DATE"
    private val LAST_MONTHLY_SPEND_REPORT_MONTH = "LAST_MONTHLY_SPEND_REPORT_MONTH"
    private val APP_NAME_1 = "APP_NAME_1"
    private val APP_NAME_2 = "APP_NAME_2"
    private val APP_NAME_3 = "APP_NAME_3"
    private val APP_NAME_4 = "APP_NAME_4"
    private val APP_NAME_5 = "APP_NAME_5"
    private val APP_NAME_6 = "APP_NAME_6"
    private val APP_NAME_7 = "APP_NAME_7"
    private val APP_NAME_8 = "APP_NAME_8"
    private val APP_PACKAGE_1 = "APP_PACKAGE_1"
    private val APP_PACKAGE_2 = "APP_PACKAGE_2"
    private val APP_PACKAGE_3 = "APP_PACKAGE_3"
    private val APP_PACKAGE_4 = "APP_PACKAGE_4"
    private val APP_PACKAGE_5 = "APP_PACKAGE_5"
    private val APP_PACKAGE_6 = "APP_PACKAGE_6"
    private val APP_PACKAGE_7 = "APP_PACKAGE_7"
    private val APP_PACKAGE_8 = "APP_PACKAGE_8"
    private val APP_ACTIVITY_CLASS_NAME_1 = "APP_ACTIVITY_CLASS_NAME_1"
    private val APP_ACTIVITY_CLASS_NAME_2 = "APP_ACTIVITY_CLASS_NAME_2"
    private val APP_ACTIVITY_CLASS_NAME_3 = "APP_ACTIVITY_CLASS_NAME_3"
    private val APP_ACTIVITY_CLASS_NAME_4 = "APP_ACTIVITY_CLASS_NAME_4"
    private val APP_ACTIVITY_CLASS_NAME_5 = "APP_ACTIVITY_CLASS_NAME_5"
    private val APP_ACTIVITY_CLASS_NAME_6 = "APP_ACTIVITY_CLASS_NAME_6"
    private val APP_ACTIVITY_CLASS_NAME_7 = "APP_ACTIVITY_CLASS_NAME_7"
    private val APP_ACTIVITY_CLASS_NAME_8 = "APP_ACTIVITY_CLASS_NAME_8"
    private val APP_USER_1 = "APP_USER_1"
    private val APP_USER_2 = "APP_USER_2"
    private val APP_USER_3 = "APP_USER_3"
    private val APP_USER_4 = "APP_USER_4"
    private val APP_USER_5 = "APP_USER_5"
    private val APP_USER_6 = "APP_USER_6"
    private val APP_USER_7 = "APP_USER_7"
    private val APP_USER_8 = "APP_USER_8"

    private val CLOCK_APP_PACKAGE = "CLOCK_APP_PACKAGE"
    private val CLOCK_APP_USER = "CLOCK_APP_USER"
    private val CLOCK_APP_CLASS_NAME = "CLOCK_APP_CLASS_NAME"
    private val CALENDAR_APP_PACKAGE = "CALENDAR_APP_PACKAGE"
    private val CALENDAR_APP_USER = "CALENDAR_APP_USER"
    private val CALENDAR_APP_CLASS_NAME = "CALENDAR_APP_CLASS_NAME"

    private val BUDGET_INCOME = "BUDGET_INCOME"
    private val BUDGET_INVESTMENT = "BUDGET_INVESTMENT"
    private val BUDGET_RENT = "BUDGET_RENT"
    private val BUDGET_FIXED_PAYMENTS_JSON = "BUDGET_FIXED_PAYMENTS_JSON"
    private val BUDGET_REMINDER_ENABLED = "BUDGET_REMINDER_ENABLED"
    private val BUDGET_REMINDER_DAY = "BUDGET_REMINDER_DAY"
    private val BUDGET_REMINDER_LAST_FIRED_DATE = "BUDGET_REMINDER_LAST_FIRED_DATE"
    private val SAVINGS_GOAL = "SAVINGS_GOAL"
    private val SAVINGS_ENTRIES_JSON = "SAVINGS_ENTRIES_JSON"
    private val PRIVACY_MODE = "PRIVACY_MODE"
    private val GLANCE_SHOW_BATTERY = "GLANCE_SHOW_BATTERY"
    private val GLANCE_SHOW_SPEND = "GLANCE_SHOW_SPEND"
    private val GLANCE_SHOW_ALARM = "GLANCE_SHOW_ALARM"
    private val GLANCE_SHOW_STEPS = "GLANCE_SHOW_STEPS"
    private val GLANCE_SHOW_CODES = "GLANCE_SHOW_CODES"
    private val GLANCE_BAR_OFFSET_X = "GLANCE_BAR_OFFSET_X"
    private val GLANCE_BAR_OFFSET_Y = "GLANCE_BAR_OFFSET_Y"
    private val GLANCE_ITEM_ORDER = "GLANCE_ITEM_ORDER"
    private val TIPS_ENABLED = "TIPS_ENABLED"
    private val OFFERS_FILTER_ENABLED = "OFFERS_FILTER_ENABLED"
    private val OFFER_CORRECTIONS = "OFFER_CORRECTIONS"
    private val TIP_INDEX = "TIP_INDEX"
    private val TIP_LAST_SHOWN_YEAR = "TIP_LAST_SHOWN_YEAR"
    private val TIP_LAST_SHOWN_DAY_OF_YEAR = "TIP_LAST_SHOWN_DAY_OF_YEAR"
    private val DEEP_MODE_ACTIVE = "DEEP_MODE_ACTIVE"
    private val DEEP_MODE_STARTED_AT = "DEEP_MODE_STARTED_AT"
    private val DEEP_MODE_KEEPS_DND = "DEEP_MODE_KEEPS_DND"
    private val DEEP_MODE_ENDS_AT = "DEEP_MODE_ENDS_AT"
    private val DEEP_MODE_GOAL = "DEEP_MODE_GOAL"
    private val DEEP_MODE_TIME_UP_AT = "DEEP_MODE_TIME_UP_AT"
    private val TASKS_ALL_DONE_DAY = "TASKS_ALL_DONE_DAY"
    private val DRAWER_SHORTCUTS_ENABLED = "DRAWER_SHORTCUTS_ENABLED"
    private val DRAWER_SHORTCUT_SCOPE = "DRAWER_SHORTCUT_SCOPE"
    private val DRAWER_SHORTCUT_DISABLED_PACKAGES = "DRAWER_SHORTCUT_DISABLED_PACKAGES"
    private val DRAWER_SHORTCUT_ENABLED_PACKAGES = "DRAWER_SHORTCUT_ENABLED_PACKAGES"
    private val SEARCH_LEARNS = "SEARCH_LEARNS"
    private val SEARCH_SUGGESTS = "SEARCH_SUGGESTS"
    private val SEARCH_COUNTS_ALL_OPENS = "SEARCH_COUNTS_ALL_OPENS"
    private val SEARCH_PINNED = "SEARCH_PINNED"
    private val SEARCH_NEVER_SUGGEST = "SEARCH_NEVER_SUGGEST"
    private val SEARCH_ENTER_KEY = "SEARCH_ENTER_KEY"
    private val SEARCH_HINT_INDEX = "SEARCH_HINT_INDEX"
    private val CHAT_GPT_ENABLED = "CHAT_GPT_ENABLED"
    private val CHAT_GPT_MODEL = "CHAT_GPT_MODEL"
    private val CHAT_GPT_REASONING_EFFORT = "CHAT_GPT_REASONING_EFFORT"
    private val CHAT_GPT_BOT_NAME = "CHAT_GPT_BOT_NAME"
    private val CHAT_GPT_PERSONA_PRESET = "CHAT_GPT_PERSONA_PRESET"
    private val CHAT_GPT_CUSTOM_PERSONA = "CHAT_GPT_CUSTOM_PERSONA"
    private val CHAT_GPT_USER_NAME = "CHAT_GPT_USER_NAME"
    private val CHAT_GPT_USER_BIRTH_YEAR = "CHAT_GPT_USER_BIRTH_YEAR"
    private val CHAT_GPT_PERSONA_ONBOARDING_DONE = "CHAT_GPT_PERSONA_ONBOARDING_DONE"
    private val CHAT_TOOL_OUTPUTS_STRIPPED = "CHAT_TOOL_OUTPUTS_STRIPPED"
    private val CHAT_CAMERA_ROW_ASKED = "CHAT_CAMERA_ROW_ASKED"

    private val DRIVE_ACCOUNT_EMAIL = "DRIVE_ACCOUNT_EMAIL"
    private val BACKUP_DAILY_ENABLED = "BACKUP_DAILY_ENABLED"
    private val BACKUP_STATUS = "BACKUP_STATUS"
    private val BACKUP_PROGRESS_PERCENT = "BACKUP_PROGRESS_PERCENT"
    private val BACKUP_LAST_AT = "BACKUP_LAST_AT"
    private val BACKUP_LAST_SIZE_BYTES = "BACKUP_LAST_SIZE_BYTES"
    private val BACKUP_LAST_ERROR = "BACKUP_LAST_ERROR"
    private val BACKUP_LAST_CONTENT_HASH = "BACKUP_LAST_CONTENT_HASH"
    private val BACKUP_LAST_DRIVE_FILE_ID = "BACKUP_LAST_DRIVE_FILE_ID"
    private val BACKUP_LAST_SUCCESS_DAY = "BACKUP_LAST_SUCCESS_DAY"

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_FILENAME, 0)

    /** Dev Mode's test switches, in a file of their own so backups leave them out (see backup_rules.xml). */
    private val devSwitchPrefs: SharedPreferences by lazy { context.getSharedPreferences(DEV_SWITCHES_FILE, 0) }

    /**
     * Drops keys from the retired hidden-apps feature so apps hidden on an
     * older version show up everywhere again. Safe to call on every launch.
     */
    fun dropRetiredHiddenAppKeys() {
        prefs.edit {
            RETIRED_HIDDEN_APP_KEYS.forEach { remove(it) }
        }
    }

    var glanceShowBattery: Boolean
        get() = prefs.getBoolean(GLANCE_SHOW_BATTERY, true)
        set(value) = prefs.edit { putBoolean(GLANCE_SHOW_BATTERY, value).apply() }

    var glanceShowSpend: Boolean
        get() = prefs.getBoolean(GLANCE_SHOW_SPEND, true)
        set(value) = prefs.edit { putBoolean(GLANCE_SHOW_SPEND, value).apply() }

    var glanceShowAlarm: Boolean
        get() = prefs.getBoolean(GLANCE_SHOW_ALARM, true)
        set(value) = prefs.edit { putBoolean(GLANCE_SHOW_ALARM, value).apply() }

    var glanceShowSteps: Boolean
        get() = prefs.getBoolean(GLANCE_SHOW_STEPS, false)
        set(value) = prefs.edit { putBoolean(GLANCE_SHOW_STEPS, value).apply() }

    /** One-time codes from SMS on the glance line. Needs SMS access to do anything. */
    var glanceShowCodes: Boolean
        get() = prefs.getBoolean(GLANCE_SHOW_CODES, true)
        set(value) = prefs.edit { putBoolean(GLANCE_SHOW_CODES, value).apply() }

    var glanceBarOffsetX: Float
        get() = prefs.getFloat(GLANCE_BAR_OFFSET_X, 0f)
        set(value) = prefs.edit { putFloat(GLANCE_BAR_OFFSET_X, value).apply() }

    var glanceBarOffsetY: Float
        get() = prefs.getFloat(GLANCE_BAR_OFFSET_Y, 0f)
        set(value) = prefs.edit { putFloat(GLANCE_BAR_OFFSET_Y, value).apply() }

    var glanceItemOrder: String
        get() = prefs.getString(GLANCE_ITEM_ORDER, "battery,spend,alarm,steps") ?: "battery,spend,alarm,steps"
        set(value) = prefs.edit { putString(GLANCE_ITEM_ORDER, value).apply() }

    var firstOpen: Boolean
        get() = prefs.getBoolean(FIRST_OPEN, true)
        set(value) = prefs.edit { putBoolean(FIRST_OPEN, value).apply() }

    var firstOpenTime: Long
        get() = prefs.getLong(FIRST_OPEN_TIME, 0L)
        set(value) = prefs.edit { putLong(FIRST_OPEN_TIME, value).apply() }

    /**
     * The home tour step still to show (a `TourStep` name), or null once it's
     * done. Stored rather than held in memory: granting the home role
     * relaunches home, and the tour has to pick up where it was.
     */
    var homeTourStep: String?
        get() = prefs.getString(HOME_TOUR_STEP, null)
        set(value) = prefs.edit { putString(HOME_TOUR_STEP, value).apply() }

    /**
     * Last time (epoch millis) we surfaced the just-in-time rationale for a
     * given permission key. 0 means never. Used to throttle re-prompts after
     * a "later" so we don't badger the user.
     */
    fun permissionAskedAt(key: String): Long =
        prefs.getLong(PERMISSION_ASKED_AT_PREFIX + key, 0L)

    fun setPermissionAskedAt(key: String, value: Long) {
        prefs.edit { putLong(PERMISSION_ASKED_AT_PREFIX + key, value).apply() }
    }

    var firstSettingsOpen: Boolean
        get() = prefs.getBoolean(FIRST_SETTINGS_OPEN, true)
        set(value) = prefs.edit { putBoolean(FIRST_SETTINGS_OPEN, value).apply() }

    var lockModeOn: Boolean
        get() = prefs.getBoolean(LOCK_MODE, false)
        set(value) = prefs.edit { putBoolean(LOCK_MODE, value).apply() }

    var autoShowKeyboard: Boolean
        get() = prefs.getBoolean(AUTO_SHOW_KEYBOARD, true)
        set(value) = prefs.edit { putBoolean(AUTO_SHOW_KEYBOARD, value).apply() }

    /** Home's music line above the dock. Mirrored to config.json as appearance.nowPlaying. */
    var nowPlayingEnabled: Boolean
        get() = prefs.getBoolean(NOW_PLAYING, false)
        set(value) = prefs.edit { putBoolean(NOW_PLAYING, value).apply() }

    /** Settings > Labs > Widgets. Mirrored to config.json as labs.widgets; change it through WidgetsLab.setEnabled. */
    var widgetsEnabled: Boolean
        get() = prefs.getBoolean(WIDGETS_LAB, false)
        set(value) = prefs.edit { putBoolean(WIDGETS_LAB, value).apply() }

    /**
     * Settings > Labs > Show pointer: while an AI agent uses the phone, a small
     * pointer glides to where it taps, swipes and types. Off until turned on.
     * Mirrored to config.json as labs.agentPointer. Full build only.
     */
    var agentPointer: Boolean
        get() = prefs.getBoolean(AGENT_POINTER, false)
        set(value) = prefs.edit { putBoolean(AGENT_POINTER, value).apply() }

    /**
     * Settings > Labs > Dev Mode: AI agents on computers with AI agents on may
     * install apps they build without a tap, test them and read their crashes
     * ([com.vkpdeveloper.ftw.link.DevMode]). Off until turned on. Mirrored to
     * config.json as labs.devMode. Full build only; call Link.featuresChanged after.
     */
    var devMode: Boolean
        get() = prefs.getBoolean(DEV_MODE, false)
        set(value) = prefs.edit { putBoolean(DEV_MODE, value).apply() }

    /** Dev Mode's test apps: the only apps its shell commands may act on. Apps it installs join on their own. Mirrored as labs.devApps. */
    var devApps: Set<String>
        get() = prefs.getStringSet(DEV_APPS, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(DEV_APPS, value.toSortedSet()) }

    /** Dev Mode's debugging lane: CalmOS keeps Wireless debugging on and uses it for installs, logs and shell. Mirrored as labs.devShell. */
    var devShell: Boolean
        get() = prefs.getBoolean(DEV_SHELL, false)
        set(value) = prefs.edit { putBoolean(DEV_SHELL, value).apply() }

    /**
     * Dev Mode's test display: runs an agent asks for go on a screen of their own that
     * CalmOS makes, off the phone's own screen ([com.vkpdeveloper.ftw.link.DevDisplay]).
     * Mirrored as labs.devDisplay.
     */
    var devDisplay: Boolean
        get() = prefs.getBoolean(DEV_DISPLAY, false)
        set(value) = prefs.edit { putBoolean(DEV_DISPLAY, value).apply() }

    /**
     * Multi test display: each agent's Dev Mode run gets a test display of its own, up to
     * [com.vkpdeveloper.ftw.link.DevDisplayRules.MAX] at once; off, one in all. Mirrored as labs.devMultiDisplay.
     */
    var devMultiDisplay: Boolean
        get() = prefs.getBoolean(DEV_MULTI_DISPLAY, false)
        set(value) = prefs.edit { putBoolean(DEV_MULTI_DISPLAY, value).apply() }

    /**
     * Background runs (Settings > Labs): an agent the person tells to work in the background does it on a hidden
     * display of its own, in any app but payment apps ([com.vkpdeveloper.ftw.link.BackgroundRules]). Off by default.
     * Mirrored as labs.backgroundRuns.
     */
    var backgroundRuns: Boolean
        get() = prefs.getBoolean(BACKGROUND_RUNS, false)
        set(value) = prefs.edit { putBoolean(BACKGROUND_RUNS, value).apply() }

    /**
     * Dev Mode's test switches CalmOS changed, each with its value before and the value CalmOS set
     * ([com.vkpdeveloper.ftw.link.DevSwitchRules.encode]), so Restore can put them back after a restart or
     * a display size change recreates CalmOS. App state, not mirrored; written at once, since it's what puts
     * the phone back. Kept in its own file, left out of backups: the values before only mean something on this phone.
     */
    var devSwitches: String
        get() = devSwitchPrefs.getString(DEV_SWITCHES, "") ?: ""
        set(value) = devSwitchPrefs.edit(commit = true) { putString(DEV_SWITCHES, value) }

    /** Whether Dev Mode's debugging lane was paired with Wireless debugging (its key lives in no-backup files). Not mirrored. */
    var devShellPaired: Boolean
        get() = prefs.getBoolean(DEV_SHELL_PAIRED, false)
        set(value) = prefs.edit { putBoolean(DEV_SHELL_PAIRED, value).apply() }

    /** Settings > Computers. Mirrored to config.json as companion.*; call Link.sync after changing them. */
    var companionEnabled: Boolean
        get() = prefs.getBoolean(COMPANION_ENABLED, false)
        set(value) = prefs.edit { putBoolean(COMPANION_ENABLED, value).apply() }

    var companionNotifications: Boolean
        get() = prefs.getBoolean(COMPANION_NOTIFICATIONS, false)
        set(value) = prefs.edit { putBoolean(COMPANION_NOTIFICATIONS, value).apply() }

    /** Apps whose notifications stay off computers. Empty means every app, so apps installed later are on. */
    var companionNotificationsOff: Set<String>
        get() = prefs.getStringSet(COMPANION_NOTIFICATIONS_OFF, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(COMPANION_NOTIFICATIONS_OFF, value.toSortedSet()) }

    var companionCalls: Boolean
        get() = prefs.getBoolean(COMPANION_CALLS, false)
        set(value) = prefs.edit { putBoolean(COMPANION_CALLS, value).apply() }

    var companionPhotos: Boolean
        get() = prefs.getBoolean(COMPANION_PHOTOS, false)
        set(value) = prefs.edit { putBoolean(COMPANION_PHOTOS, value).apply() }

    var companionScreenTime: Boolean
        get() = prefs.getBoolean(COMPANION_SCREEN_TIME, false)
        set(value) = prefs.edit { putBoolean(COMPANION_SCREEN_TIME, value).apply() }

    /** Nearby: a Bluetooth beacon paired computers can sense. Off by default; change it through LinkProximity.setEnabled. */
    var companionNearby: Boolean
        get() = prefs.getBoolean(COMPANION_NEARBY, false)
        set(value) = prefs.edit { putBoolean(COMPANION_NEARBY, value).apply() }

    /** Copies made on the phone go to computers on their own. On by default, as before the switch existed. */
    var companionClipboard: Boolean
        get() = prefs.getBoolean(COMPANION_CLIPBOARD, true)
        set(value) = prefs.edit { putBoolean(COMPANION_CLIPBOARD, value).apply() }

    /**
     * Show agent activity: while an AI agent uses the phone, its notification
     * says what it does, and on Android 16 a status bar chip shows the agent's
     * mark and one word. On by default. Off, the quiet notification with Stop stays.
     */
    var agentActivity: Boolean
        get() = prefs.getBoolean(AGENT_ACTIVITY, true)
        set(value) = prefs.edit { putBoolean(AGENT_ACTIVITY, value).apply() }

    /** The one-time "Live updates are off" notice went up, or wasn't needed. Device state, not backed up. */
    var liveUpdatesPromptDone: Boolean
        get() = prefs.getBoolean(LIVE_UPDATES_PROMPT_DONE, false)
        set(value) = prefs.edit { putBoolean(LIVE_UPDATES_PROMPT_DONE, value).apply() }

    /**
     * Android allowed Live updates, but the last agent notification still
     * wasn't shown as one: a phone's own switch (OxygenOS's "Show Live
     * Updates on Live Alerts") is off. Device state, not backed up.
     */
    var liveUpdatesRefused: Boolean
        get() = prefs.getBoolean(LIVE_UPDATES_REFUSED, false)
        set(value) = prefs.edit { putBoolean(LIVE_UPDATES_REFUSED, value).apply() }

    /** Control from computers. Off until turned on, and only with [companionControlConsent]. Device state, not backed up. */
    var companionControl: Boolean
        get() = prefs.getBoolean(COMPANION_CONTROL, false)
        set(value) = prefs.edit { putBoolean(COMPANION_CONTROL, value).apply() }

    /** The person accepted Control from computers' disclosure on this phone. Device state, not backed up. */
    var companionControlConsent: Boolean
        get() = prefs.getBoolean(COMPANION_CONTROL_CONSENT, false)
        set(value) = prefs.edit { putBoolean(COMPANION_CONTROL_CONSENT, value).apply() }

    /**
     * Settings > Computers > Notifications > Sync Do Not Disturb: computers go
     * quiet while the phone is on Do Not Disturb. On by default, as computers
     * always did before the switch existed.
     */
    var companionDndSync: Boolean
        get() = prefs.getBoolean(COMPANION_DND_SYNC, true)
        set(value) = prefs.edit { putBoolean(COMPANION_DND_SYNC, value).apply() }

    /**
     * Settings > Computers > Notifications > Show during Do Not Disturb:
     * computers still show what Do Not Disturb silences on the phone. Only
     * counts while [companionDndSync] is off.
     */
    var companionNotifyDuringDnd: Boolean
        get() = prefs.getBoolean(COMPANION_NOTIFY_DURING_DND, false)
        set(value) = prefs.edit { putBoolean(COMPANION_NOTIFY_DURING_DND, value).apply() }

    /** Phone files: a computer's file manager, through ftw's All files access. Full build only. */
    var companionFiles: Boolean
        get() = prefs.getBoolean(COMPANION_FILES, false)
        set(value) = prefs.edit { putBoolean(COMPANION_FILES, value).apply() }

    /** Text messages, picture texts included, read and sent from computers. Full build only. */
    var companionTexts: Boolean
        get() = prefs.getBoolean(COMPANION_TEXTS, false)
        set(value) = prefs.edit { putBoolean(COMPANION_TEXTS, value).apply() }

    /** The phone's call history on computers. Off by default. Full build only. */
    var companionCallLog: Boolean
        get() = prefs.getBoolean(COMPANION_CALL_LOG, false)
        set(value) = prefs.edit { putBoolean(COMPANION_CALL_LOG, value).apply() }

    /** Computers may ask for a photo, a scan or the live camera; each use still needs a tap on the phone. On by default. */
    var companionCamera: Boolean
        get() = prefs.getBoolean(COMPANION_CAMERA, true)
        set(value) = prefs.edit { putBoolean(COMPANION_CAMERA, value).apply() }

    /** Home's next calendar event line. Mirrored to config.json as appearance.nextEvent. */
    var eventLineEnabled: Boolean
        get() = prefs.getBoolean(EVENT_LINE, true)
        set(value) = prefs.edit { putBoolean(EVENT_LINE, value).apply() }

    /** Home's line for rides and deliveries. Mirrored to config.json as appearance.ordersAndRides. */
    var ordersLineEnabled: Boolean
        get() = prefs.getBoolean(ORDERS_LINE, true)
        set(value) = prefs.edit { putBoolean(ORDERS_LINE, value).apply() }

    /** Home's line for other live notifications. Mirrored to config.json as appearance.liveUpdates. */
    var liveLineEnabled: Boolean
        get() = prefs.getBoolean(LIVE_LINE, true)
        set(value) = prefs.edit { putBoolean(LIVE_LINE, value).apply() }

    /** Home line items hidden with "Not now", as JSON {key: untilMillis}. State only, never in config.json. */
    var homeLineNotNow: String
        get() = prefs.getString(HOME_LINE_NOT_NOW, "").orEmpty()
        set(value) = prefs.edit { putString(HOME_LINE_NOT_NOW, value).apply() }

    var dailyWallpaper: Boolean
        get() = prefs.getBoolean(DAILY_WALLPAPER, false)
        set(value) = prefs.edit { putBoolean(DAILY_WALLPAPER, value).apply() }

    var dailyWallpaperUrl: String
        get() = prefs.getString(DAILY_WALLPAPER_URL, "").toString()
        set(value) = prefs.edit { putString(DAILY_WALLPAPER_URL, value).apply() }

    var homeAppsNum: Int
        get() = prefs.getInt(HOME_APPS_NUM, 4)
        set(value) = prefs.edit { putInt(HOME_APPS_NUM, value).apply() }

    var homeAlignment: Int
        get() = prefs.getInt(HOME_ALIGNMENT, Gravity.END)
        set(value) = prefs.edit { putInt(HOME_ALIGNMENT, value).apply() }

    var homeBottomAlignment: Boolean
        get() = prefs.getBoolean(HOME_BOTTOM_ALIGNMENT, true)
        set(value) = prefs.edit { putBoolean(HOME_BOTTOM_ALIGNMENT, value).apply() }

    var hideHomeApps: Boolean
        get() = prefs.getBoolean(HIDE_HOME_APPS, false)
        set(value) = prefs.edit { putBoolean(HIDE_HOME_APPS, value).apply() }

    /**
     * What the home content area shows: [Constants.HomeContent] APPS / HABITS
     * / OFF. Migrates from the legacy [hideHomeApps] boolean the first time
     * it's read with no stored value (true → OFF, false → APPS).
     */
    var homeContent: Int
        get() = prefs.getInt(
            HOME_CONTENT,
            if (prefs.getBoolean(HIDE_HOME_APPS, false)) Constants.HomeContent.OFF
            else Constants.HomeContent.APPS,
        )
        set(value) = prefs.edit { putInt(HOME_CONTENT, value).apply() }

    var appLabelAlignment: Int
        get() = prefs.getInt(APP_LABEL_ALIGNMENT, Gravity.END)
        set(value) = prefs.edit { putInt(APP_LABEL_ALIGNMENT, value).apply() }

    var showStatusBar: Boolean
        get() = prefs.getBoolean(STATUS_BAR, false)
        set(value) = prefs.edit { putBoolean(STATUS_BAR, value).apply() }

    var dateTimeVisibility: Int
        get() = prefs.getInt(DATE_TIME_VISIBILITY, Constants.DateTime.ON)
        set(value) = prefs.edit { putInt(DATE_TIME_VISIBILITY, value).apply() }

    var appTheme: Int
        get() = prefs.getInt(APP_THEME, AppCompatDelegate.MODE_NIGHT_YES)
        set(value) = prefs.edit { putInt(APP_THEME, value).apply() }

    var textSizeScale: Float
        get() = prefs.getFloat(TEXT_SIZE_SCALE, 1.0f)
        set(value) = prefs.edit { putFloat(TEXT_SIZE_SCALE, value).apply() }

    var appFont: String
        get() = prefs.getString(APP_FONT, "system").orEmpty().ifBlank { "system" }
        set(value) = prefs.edit { putString(APP_FONT, value).apply() }

    /** Launcher-wide text color ("ink") id, e.g. "paper", "rose", "matrix". */
    var appInk: String
        get() = prefs.getString(APP_INK, "paper").orEmpty().ifBlank { "paper" }
        set(value) = prefs.edit { putString(APP_INK, value).apply() }

    /** Launcher look: "paper" (flat) or "glass". */
    var appStyle: String
        get() = prefs.getString(APP_STYLE, "paper").orEmpty().ifBlank { "paper" }
        set(value) = prefs.edit { putString(APP_STYLE, value).apply() }

    /** Glass blur id: "off", "low", "medium" or "high". */
    var glassBlur: String
        get() = prefs.getString(GLASS_BLUR, "medium").orEmpty().ifBlank { "medium" }
        set(value) = prefs.edit { putString(GLASS_BLUR, value).apply() }

    /** Display currency ISO code (e.g. "INR", "USD"). Blank until first detected. */
    var appCurrency: String
        get() = prefs.getString(APP_CURRENCY, "").orEmpty()
        set(value) = prefs.edit { putString(APP_CURRENCY, value).apply() }

    /** The currency was picked in Settings or taken from a bank text; a later bank text won't change it. */
    var appCurrencySettled: Boolean
        get() = prefs.getBoolean(APP_CURRENCY_SETTLED, false)
        set(value) = prefs.edit { putBoolean(APP_CURRENCY_SETTLED, value).apply() }

    /**
     * Per-app search aliases as a JSON object: `{ "<package>": ["alias1", ...] }`.
     * This is the live store the drawer index reads; it is mirrored to the
     * Room `app_aliases` table (durable) and `config.json` (backup/share) via
     * [com.vkpdeveloper.ftw.helper.AppAliasController].
     */
    var appAliasesJson: String
        get() = prefs.getString(APP_ALIASES, "").orEmpty()
        set(value) = prefs.edit { putString(APP_ALIASES, value).apply() }

    /**
     * Saved links as a JSON array of `{ id, name, url }`, owned by
     * [com.vkpdeveloper.ftw.links.LinkController] and mirrored to `config.json`.
     * Blank means links were never touched.
     */
    var savedLinksJson: String
        get() = prefs.getString(SAVED_LINKS, "").orEmpty()
        set(value) = prefs.edit { putString(SAVED_LINKS, value).apply() }

    var hideSetDefaultLauncher: Boolean
        get() = prefs.getBoolean(HIDE_SET_DEFAULT_LAUNCHER, false)
        set(value) = prefs.edit { putBoolean(HIDE_SET_DEFAULT_LAUNCHER, value).apply() }

    var screenTimeEnabled: Boolean
        get() = prefs.getBoolean(SCREEN_TIME_ENABLED, true)
        set(value) = prefs.edit { putBoolean(SCREEN_TIME_ENABLED, value).apply() }

    var screenTimeLastUpdated: Long
        get() = prefs.getLong(SCREEN_TIME_LAST_UPDATED, 0L)
        set(value) = prefs.edit { putLong(SCREEN_TIME_LAST_UPDATED, value).apply() }

    var launcherRestartTimestamp: Long
        get() = prefs.getLong(LAUNCHER_RESTART_TIMESTAMP, 0L)
        set(value) = prefs.edit { putLong(LAUNCHER_RESTART_TIMESTAMP, value).apply() }

    var toShowHintCounter: Int
        get() = prefs.getInt(SHOW_HINT_COUNTER, 1)
        set(value) = prefs.edit { putInt(SHOW_HINT_COUNTER, value).apply() }

    var aboutClicked: Boolean
        get() = prefs.getBoolean(ABOUT_CLICKED, false)
        set(value) = prefs.edit { putBoolean(ABOUT_CLICKED, value).apply() }

    var swipeDownAction: Int
        get() = prefs.getInt(SWIPE_DOWN_ACTION, Constants.SwipeDownAction.NOTIFICATIONS)
        set(value) = prefs.edit { putInt(SWIPE_DOWN_ACTION, value).apply() }

    var appName1: String
        get() = prefs.getString(APP_NAME_1, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_1, value).apply() }

    var appName2: String
        get() = prefs.getString(APP_NAME_2, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_2, value).apply() }

    var appName3: String
        get() = prefs.getString(APP_NAME_3, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_3, value).apply() }

    var appName4: String
        get() = prefs.getString(APP_NAME_4, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_4, value).apply() }

    var appName5: String
        get() = prefs.getString(APP_NAME_5, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_5, value).apply() }

    var appName6: String
        get() = prefs.getString(APP_NAME_6, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_6, value).apply() }

    var appName7: String
        get() = prefs.getString(APP_NAME_7, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_7, value).apply() }

    var appName8: String
        get() = prefs.getString(APP_NAME_8, "").toString()
        set(value) = prefs.edit { putString(APP_NAME_8, value).apply() }

    var appPackage1: String
        get() = prefs.getString(APP_PACKAGE_1, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_1, value).apply() }

    var appPackage2: String
        get() = prefs.getString(APP_PACKAGE_2, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_2, value).apply() }

    var appPackage3: String
        get() = prefs.getString(APP_PACKAGE_3, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_3, value).apply() }

    var appPackage4: String
        get() = prefs.getString(APP_PACKAGE_4, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_4, value).apply() }

    var appPackage5: String
        get() = prefs.getString(APP_PACKAGE_5, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_5, value).apply() }

    var appPackage6: String
        get() = prefs.getString(APP_PACKAGE_6, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_6, value).apply() }

    var appPackage7: String
        get() = prefs.getString(APP_PACKAGE_7, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_7, value).apply() }

    var appPackage8: String
        get() = prefs.getString(APP_PACKAGE_8, "").toString()
        set(value) = prefs.edit { putString(APP_PACKAGE_8, value).apply() }

    var appActivityClassName1: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_1, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_1, value).apply() }

    var appActivityClassName2: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_2, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_2, value).apply() }

    var appActivityClassName3: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_3, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_3, value).apply() }

    var appActivityClassName4: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_4, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_4, value).apply() }

    var appActivityClassName5: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_5, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_5, value).apply() }

    var appActivityClassName6: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_6, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_6, value).apply() }

    var appActivityClassName7: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_7, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_7, value).apply() }

    var appActivityClassName8: String?
        get() = prefs.getString(APP_ACTIVITY_CLASS_NAME_8, "").toString()
        set(value) = prefs.edit { putString(APP_ACTIVITY_CLASS_NAME_8, value).apply() }

    var appUser1: String
        get() = prefs.getString(APP_USER_1, "").toString()
        set(value) = prefs.edit { putString(APP_USER_1, value).apply() }

    var appUser2: String
        get() = prefs.getString(APP_USER_2, "").toString()
        set(value) = prefs.edit { putString(APP_USER_2, value).apply() }

    var appUser3: String
        get() = prefs.getString(APP_USER_3, "").toString()
        set(value) = prefs.edit { putString(APP_USER_3, value).apply() }

    var appUser4: String
        get() = prefs.getString(APP_USER_4, "").toString()
        set(value) = prefs.edit { putString(APP_USER_4, value).apply() }

    var appUser5: String
        get() = prefs.getString(APP_USER_5, "").toString()
        set(value) = prefs.edit { putString(APP_USER_5, value).apply() }

    var appUser6: String
        get() = prefs.getString(APP_USER_6, "").toString()
        set(value) = prefs.edit { putString(APP_USER_6, value).apply() }

    var appUser7: String
        get() = prefs.getString(APP_USER_7, "").toString()
        set(value) = prefs.edit { putString(APP_USER_7, value).apply() }

    var appUser8: String
        get() = prefs.getString(APP_USER_8, "").toString()
        set(value) = prefs.edit { putString(APP_USER_8, value).apply() }

    var clockAppPackage: String
        get() = prefs.getString(CLOCK_APP_PACKAGE, "").toString()
        set(value) = prefs.edit { putString(CLOCK_APP_PACKAGE, value).apply() }

    var clockAppUser: String
        get() = prefs.getString(CLOCK_APP_USER, "").toString()
        set(value) = prefs.edit { putString(CLOCK_APP_USER, value).apply() }

    var clockAppClassName: String?
        get() = prefs.getString(CLOCK_APP_CLASS_NAME, "").toString()
        set(value) = prefs.edit { putString(CLOCK_APP_CLASS_NAME, value).apply() }

    var calendarAppPackage: String
        get() = prefs.getString(CALENDAR_APP_PACKAGE, "").toString()
        set(value) = prefs.edit { putString(CALENDAR_APP_PACKAGE, value).apply() }

    var calendarAppUser: String
        get() = prefs.getString(CALENDAR_APP_USER, "").toString()
        set(value) = prefs.edit { putString(CALENDAR_APP_USER, value).apply() }

    var calendarAppClassName: String?
        get() = prefs.getString(CALENDAR_APP_CLASS_NAME, "").toString()
        set(value) = prefs.edit { putString(CALENDAR_APP_CLASS_NAME, value).apply() }

    fun getAppName(location: Int): String {
        return when (location) {
            1 -> prefs.getString(APP_NAME_1, "").toString()
            2 -> prefs.getString(APP_NAME_2, "").toString()
            3 -> prefs.getString(APP_NAME_3, "").toString()
            4 -> prefs.getString(APP_NAME_4, "").toString()
            5 -> prefs.getString(APP_NAME_5, "").toString()
            6 -> prefs.getString(APP_NAME_6, "").toString()
            7 -> prefs.getString(APP_NAME_7, "").toString()
            8 -> prefs.getString(APP_NAME_8, "").toString()
            else -> ""
        }
    }

    fun getAppPackage(location: Int): String {
        return when (location) {
            1 -> prefs.getString(APP_PACKAGE_1, "").toString()
            2 -> prefs.getString(APP_PACKAGE_2, "").toString()
            3 -> prefs.getString(APP_PACKAGE_3, "").toString()
            4 -> prefs.getString(APP_PACKAGE_4, "").toString()
            5 -> prefs.getString(APP_PACKAGE_5, "").toString()
            6 -> prefs.getString(APP_PACKAGE_6, "").toString()
            7 -> prefs.getString(APP_PACKAGE_7, "").toString()
            8 -> prefs.getString(APP_PACKAGE_8, "").toString()
            else -> ""
        }
    }

    fun getAppActivityClassName(location: Int): String {
        return when (location) {
            1 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_1, "").toString()
            2 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_2, "").toString()
            3 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_3, "").toString()
            4 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_4, "").toString()
            5 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_5, "").toString()
            6 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_6, "").toString()
            7 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_7, "").toString()
            8 -> prefs.getString(APP_ACTIVITY_CLASS_NAME_8, "").toString()
            else -> ""
        }
    }

    fun getAppUser(location: Int): String {
        return when (location) {
            1 -> prefs.getString(APP_USER_1, "").toString()
            2 -> prefs.getString(APP_USER_2, "").toString()
            3 -> prefs.getString(APP_USER_3, "").toString()
            4 -> prefs.getString(APP_USER_4, "").toString()
            5 -> prefs.getString(APP_USER_5, "").toString()
            6 -> prefs.getString(APP_USER_6, "").toString()
            7 -> prefs.getString(APP_USER_7, "").toString()
            8 -> prefs.getString(APP_USER_8, "").toString()
            else -> ""
        }
    }

    /** Writes one home (Essentials) slot. Empty strings clear it. */
    fun setHomeApp(location: Int, label: String, pkg: String, className: String, user: String) {
        val keys = when (location) {
            1 -> arrayOf(APP_NAME_1, APP_PACKAGE_1, APP_ACTIVITY_CLASS_NAME_1, APP_USER_1)
            2 -> arrayOf(APP_NAME_2, APP_PACKAGE_2, APP_ACTIVITY_CLASS_NAME_2, APP_USER_2)
            3 -> arrayOf(APP_NAME_3, APP_PACKAGE_3, APP_ACTIVITY_CLASS_NAME_3, APP_USER_3)
            4 -> arrayOf(APP_NAME_4, APP_PACKAGE_4, APP_ACTIVITY_CLASS_NAME_4, APP_USER_4)
            5 -> arrayOf(APP_NAME_5, APP_PACKAGE_5, APP_ACTIVITY_CLASS_NAME_5, APP_USER_5)
            6 -> arrayOf(APP_NAME_6, APP_PACKAGE_6, APP_ACTIVITY_CLASS_NAME_6, APP_USER_6)
            7 -> arrayOf(APP_NAME_7, APP_PACKAGE_7, APP_ACTIVITY_CLASS_NAME_7, APP_USER_7)
            8 -> arrayOf(APP_NAME_8, APP_PACKAGE_8, APP_ACTIVITY_CLASS_NAME_8, APP_USER_8)
            else -> return
        }
        prefs.edit()
            .putString(keys[0], label)
            .putString(keys[1], pkg)
            .putString(keys[2], className)
            .putString(keys[3], user)
            .apply()
    }

    fun getAppRenameLabel(appPackage: String): String = prefs.getString(appPackage, "").toString()

    fun setAppRenameLabel(appPackage: String, renameLabel: String) = prefs.edit().putString(appPackage, renameLabel).apply()

    var exchangeRatesJson: String
        get() = prefs.getString(EXCHANGE_RATES_JSON, "").toString()
        set(value) = prefs.edit { putString(EXCHANGE_RATES_JSON, value).apply() }

    var exchangeRatesLastUpdated: Long
        get() = prefs.getLong(EXCHANGE_RATES_LAST_UPDATED, 0L)
        set(value) = prefs.edit { putLong(EXCHANGE_RATES_LAST_UPDATED, value).apply() }

    var configFileLastModified: Long
        get() = prefs.getLong(CONFIG_FILE_LAST_MODIFIED, 0L)
        set(value) = prefs.edit { putLong(CONFIG_FILE_LAST_MODIFIED, value).apply() }

    var configFileRootUri: String
        get() = prefs.getString(CONFIG_FILE_ROOT_URI, "").toString()
        set(value) = prefs.edit { putString(CONFIG_FILE_ROOT_URI, value).apply() }

    var budgetFileLastModified: Long
        get() = prefs.getLong(BUDGET_FILE_LAST_MODIFIED, 0L)
        set(value) = prefs.edit { putLong(BUDGET_FILE_LAST_MODIFIED, value).apply() }

    var budgetFileRootUri: String
        get() = prefs.getString(BUDGET_FILE_ROOT_URI, "").toString()
        set(value) = prefs.edit { putString(BUDGET_FILE_ROOT_URI, value).apply() }

    var habitFileLastModified: Long
        get() = prefs.getLong(HABIT_FILE_LAST_MODIFIED, 0L)
        set(value) = prefs.edit { putLong(HABIT_FILE_LAST_MODIFIED, value).apply() }

    var habitFileRootUri: String
        get() = prefs.getString(HABIT_FILE_ROOT_URI, "").toString()
        set(value) = prefs.edit { putString(HABIT_FILE_ROOT_URI, value).apply() }

    var urlTitleCache: String
        get() = prefs.getString(URL_TITLE_CACHE, "{}").toString()
        set(value) = prefs.edit { putString(URL_TITLE_CACHE, value).apply() }

    var moneyLogDirectoryUri: String
        get() = prefs.getString(MONEY_LOG_DIRECTORY_URI, "").toString()
        set(value) = prefs.edit { putString(MONEY_LOG_DIRECTORY_URI, value).apply() }

    var pendingMoneyTransactionsJson: String
        get() = prefs.getString(PENDING_MONEY_TRANSACTIONS_JSON, "[]").toString()
        set(value) = prefs.edit { putString(PENDING_MONEY_TRANSACTIONS_JSON, value).apply() }

    var processedMoneyTransactionsJson: String
        get() = prefs.getString(PROCESSED_MONEY_TRANSACTIONS_JSON, "[]").toString()
        set(value) = prefs.edit { putString(PROCESSED_MONEY_TRANSACTIONS_JSON, value).apply() }

    var lastMoneyReconciliationDate: String
        get() = prefs.getString(LAST_MONEY_RECONCILIATION_DATE, "").toString()
        set(value) = prefs.edit { putString(LAST_MONEY_RECONCILIATION_DATE, value).apply() }

    var lastMonthlySpendReportMonth: String
        get() = prefs.getString(LAST_MONTHLY_SPEND_REPORT_MONTH, "").toString()
        set(value) = prefs.edit { putString(LAST_MONTHLY_SPEND_REPORT_MONTH, value).apply() }

    /**
     * The per-launch counters search kept here before its usage tables
     * (`open_count_<key>`, `tb_<part of day>_<package>`), removed as they are
     * read. Old Drive backups still carry them, so this runs after a restore too.
     */
    fun takeLegacyUsageCounters(): Map<String, Int> {
        val counters = HashMap<String, Int>()
        for ((key, value) in prefs.all) {
            if (isUsageCounterKey(key) && value is Int) counters[key] = value
        }
        if (counters.isNotEmpty()) prefs.edit { counters.keys.forEach { remove(it) } }
        return counters
    }

    var budgetIncome: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong(BUDGET_INCOME, 0L))
        set(value) = prefs.edit { putLong(BUDGET_INCOME, java.lang.Double.doubleToRawLongBits(value)).apply() }

    var budgetInvestment: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong(BUDGET_INVESTMENT, 0L))
        set(value) = prefs.edit { putLong(BUDGET_INVESTMENT, java.lang.Double.doubleToRawLongBits(value)).apply() }

    var budgetRent: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong(BUDGET_RENT, 0L))
        set(value) = prefs.edit { putLong(BUDGET_RENT, java.lang.Double.doubleToRawLongBits(value)).apply() }

    var budgetFixedPaymentsJson: String
        get() = prefs.getString(BUDGET_FIXED_PAYMENTS_JSON, "[]").toString()
        set(value) = prefs.edit { putString(BUDGET_FIXED_PAYMENTS_JSON, value).apply() }

    var budgetReminderEnabled: Boolean
        get() = prefs.getBoolean(BUDGET_REMINDER_ENABLED, false)
        set(value) = prefs.edit { putBoolean(BUDGET_REMINDER_ENABLED, value).apply() }

    var budgetReminderDay: Int
        get() = prefs.getInt(BUDGET_REMINDER_DAY, 5)
        set(value) = prefs.edit { putInt(BUDGET_REMINDER_DAY, value).apply() }

    var budgetReminderLastFiredDate: String
        get() = prefs.getString(BUDGET_REMINDER_LAST_FIRED_DATE, "").toString()
        set(value) = prefs.edit { putString(BUDGET_REMINDER_LAST_FIRED_DATE, value).apply() }

    var savingsGoal: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong(SAVINGS_GOAL, 0L))
        set(value) = prefs.edit { putLong(SAVINGS_GOAL, java.lang.Double.doubleToRawLongBits(value)).apply() }

    var savingsEntriesJson: String
        get() = prefs.getString(SAVINGS_ENTRIES_JSON, "[]").toString()
        set(value) = prefs.edit { putString(SAVINGS_ENTRIES_JSON, value).apply() }

    var privacyMode: Boolean
        get() = prefs.getBoolean(PRIVACY_MODE, false)
        set(value) = prefs.edit { putBoolean(PRIVACY_MODE, value).apply() }

    /**
     * User-facing toggle for the daily launcher tip dialog. Mirrored to
     * `config.json` via [com.vkpdeveloper.ftw.config.AppConfigStore]. When
     * `false`, the dialog is suppressed entirely until the user re-enables
     * it from Settings.
     */
    var tipsEnabled: Boolean
        get() = prefs.getBoolean(TIPS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(TIPS_ENABLED, value).apply() }

    /** Whether a tips choice was ever saved. A new install has none and starts with tips off. */
    val hasTipsChoice: Boolean
        get() = prefs.contains(TIPS_ENABLED)

    var offersFilterEnabled: Boolean
        get() = prefs.getBoolean(OFFERS_FILTER_ENABLED, false)
        set(value) = prefs.edit { putBoolean(OFFERS_FILTER_ENABLED, value).apply() }

    /** JSON array of [com.vkpdeveloper.ftw.offers.OfferCorrection]. */
    var offerCorrectionsJson: String
        get() = prefs.getString(OFFER_CORRECTIONS, "").orEmpty()
        set(value) = prefs.edit { putString(OFFER_CORRECTIONS, value).apply() }

    /**
     * Snooze notifications Do Not Disturb would silence until it ends, for
     * phones that still show them in the shade. Mirrored to `config.json`;
     * [com.vkpdeveloper.ftw.notifications.NotificationHider] acts on changes.
     */
    var hideNotificationsDuringDnd: Boolean
        get() = prefs.getBoolean(HIDE_NOTIFICATIONS_DURING_DND, false)
        set(value) = prefs.edit { putBoolean(HIDE_NOTIFICATIONS_DURING_DND, value).apply() }

    /**
     * Snooze notifications while the shade is closed, so they only show once
     * it is pulled down. Needs the accessibility service to see the shade.
     * Mirrored to `config.json`; [com.vkpdeveloper.ftw.notifications.NotificationHider]
     * acts on changes.
     */
    var notificationsOnlyInShade: Boolean
        get() = prefs.getBoolean(NOTIFICATIONS_ONLY_IN_SHADE, false)
        set(value) = prefs.edit { putBoolean(NOTIFICATIONS_ONLY_IN_SHADE, value).apply() }

    /** App lock: off by default. Mirrored to `config.json` with [appLockPackages]. */
    var appLockEnabled: Boolean
        get() = prefs.getBoolean(APP_LOCK_ENABLED, false)
        set(value) = prefs.edit { putBoolean(APP_LOCK_ENABLED, value) }

    /**
     * Settings > System > Share anonymous usage. On for installs from before
     * the tour asked; a new install saves Off on first open until the tour's
     * question is answered. Mirrored to `config.json`;
     * [com.vkpdeveloper.ftw.analytics.Analytics] watches it.
     */
    var shareUsage: Boolean
        get() = prefs.getBoolean(SHARE_USAGE, true)
        set(value) = prefs.edit { putBoolean(SHARE_USAGE, value) }

    /** Whether a share-usage choice was ever saved. A new install has none on its first open. */
    val hasShareUsageChoice: Boolean
        get() = prefs.contains(SHARE_USAGE)

    /** The tour's "Share anonymous feature usage?" got an answer, so Skip no longer asks it. */
    var usageQuestionAsked: Boolean
        get() = prefs.getBoolean(USAGE_QUESTION_ASKED, false)
        set(value) = prefs.edit { putBoolean(USAGE_QUESTION_ASKED, value) }

    /** "Hold Search to capture" showed once, the first time AI was turned on. */
    var captureTipShown: Boolean
        get() = prefs.getBoolean(CAPTURE_TIP_SHOWN, false)
        set(value) = prefs.edit { putBoolean(CAPTURE_TIP_SHOWN, value) }

    /**
     * Settings > Updates > Check automatically. Only the full build updates
     * itself; on by default. Mirrored to `config.json`.
     */
    var updateAutoCheck: Boolean
        get() = prefs.getBoolean(UPDATE_AUTO_CHECK, true)
        set(value) = prefs.edit { putBoolean(UPDATE_AUTO_CHECK, value) }

    /** App state for the updater: when GitHub was last asked for the latest release. */
    var updateCheckedAt: Long
        get() = prefs.getLong("UPDATE_CHECKED_AT", 0L)
        set(value) = prefs.edit { putLong("UPDATE_CHECKED_AT", value) }

    /** App state for the updater: the latest release it read from GitHub, as JSON. */
    var updateLatestJson: String
        get() = prefs.getString("UPDATE_LATEST", "").orEmpty()
        set(value) = prefs.edit { putString("UPDATE_LATEST", value) }

    /**
     * App state for the updater: the ETag of GitHub's answer behind
     * [updateLatestJson], sent back so an unchanged release costs a 304.
     */
    var updateEtag: String
        get() = prefs.getString("UPDATE_ETAG", "").orEmpty()
        set(value) = prefs.edit { putString("UPDATE_ETAG", value) }

    /** App state for the updater: the version whose APK is downloaded and checked. */
    var updateReadyVersion: String
        get() = prefs.getString("UPDATE_READY_VERSION", "").orEmpty()
        set(value) = prefs.edit { putString("UPDATE_READY_VERSION", value) }

    /** App state for the updater: the version the "ready to install" notification was shown for. */
    var updateNotifiedVersion: String
        get() = prefs.getString("UPDATE_NOTIFIED_VERSION", "").orEmpty()
        set(value) = prefs.edit { putString("UPDATE_NOTIFIED_VERSION", value) }

    /** App state for the updater: the version the "is out" notification was shown for (not yet downloaded). */
    var updateAvailableNotifiedVersion: String
        get() = prefs.getString("UPDATE_AVAILABLE_NOTIFIED_VERSION", "").orEmpty()
        set(value) = prefs.edit { putString("UPDATE_AVAILABLE_NOTIFIED_VERSION", value) }

    /** App state for analytics: features used at least once, so the first use is marked. */
    var analyticsFeaturesSeen: Set<String>
        get() = prefs.getStringSet("ANALYTICS_FEATURES_SEEN", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("ANALYTICS_FEATURES_SEEN", value) }

    /** App state for analytics: when app_opened was last sent. */
    var analyticsLastOpenAt: Long
        get() = prefs.getLong("ANALYTICS_LAST_OPEN_AT", 0L)
        set(value) = prefs.edit { putLong("ANALYTICS_LAST_OPEN_AT", value) }

    /** App state for analytics: the local day (yyyy-MM-dd) the last features_snapshot went out. */
    var analyticsSnapshotDay: String
        get() = prefs.getString("ANALYTICS_SNAPSHOT_DAY", "").orEmpty()
        set(value) = prefs.edit { putString("ANALYTICS_SNAPSHOT_DAY", value) }

    var appLockPackages: Set<String>
        get() = prefs.getStringSet(APP_LOCK_PACKAGES, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(APP_LOCK_PACKAGES, value.toSortedSet()) }

    /**
     * Aesthetic "dock mode": when enabled, the home screen hides its content
     * and shows a large centered clock while the phone is charging AND held
     * in physical landscape (detected via the accelerometer, not the app's
     * own orientation). Disabled by default. Mirrored to `config.json`.
     */
    var dockModeEnabled: Boolean
        get() = prefs.getBoolean(DOCK_MODE, false)
        set(value) = prefs.edit { putBoolean(DOCK_MODE, value).apply() }

    /**
     * The small "9:41 · Tue 13 Dec · 82%" line at the top of home. On unless
     * the status bar is showing, which already says the same. Mirrored to `config.json`.
     */
    var homeTimeLine: Boolean
        get() = prefs.getBoolean(HOME_TIME_LINE, !showStatusBar)
        set(value) = prefs.edit { putBoolean(HOME_TIME_LINE, value).apply() }

    /** The one toast that says double-tap to lock is off has been shown. Prefs only. */
    var doubleTapLockHintShown: Boolean
        get() = prefs.getBoolean(DOUBLE_TAP_LOCK_HINT_SHOWN, false)
        set(value) = prefs.edit { putBoolean(DOUBLE_TAP_LOCK_HINT_SHOWN, value).apply() }

    /**
     * Index of the next tip to surface in [com.vkpdeveloper.ftw.tips.LauncherTips.SHOWN].
     * Pure app state — kept in [Prefs] only, never mirrored to `config.json`.
     */
    var tipIndex: Int
        get() = prefs.getInt(TIP_INDEX, 0)
        set(value) = prefs.edit { putInt(TIP_INDEX, value).apply() }

    /**
     * Year of the last day on which we displayed a tip. Combined with
     * [tipLastShownDayOfYear] this gives a unique day key without needing
     * `java.time` (which is API 26+).
     */
    var tipLastShownYear: Int
        get() = prefs.getInt(TIP_LAST_SHOWN_YEAR, 0)
        set(value) = prefs.edit { putInt(TIP_LAST_SHOWN_YEAR, value).apply() }

    var tipLastShownDayOfYear: Int
        get() = prefs.getInt(TIP_LAST_SHOWN_DAY_OF_YEAR, -1)
        set(value) = prefs.edit { putInt(TIP_LAST_SHOWN_DAY_OF_YEAR, value).apply() }

    var deepModeActive: Boolean
        get() = prefs.getBoolean(DEEP_MODE_ACTIVE, false)
        set(value) = prefs.edit { putBoolean(DEEP_MODE_ACTIVE, value).apply() }

    var deepModeStartedAt: Long
        get() = prefs.getLong(DEEP_MODE_STARTED_AT, 0L)
        set(value) = prefs.edit { putLong(DEEP_MODE_STARTED_AT, value).apply() }

    /** The user's own Do Not Disturb was already on when the session started, so ending it leaves DND on. */
    var deepModeKeepsDnd: Boolean
        get() = prefs.getBoolean(DEEP_MODE_KEEPS_DND, false)
        set(value) = prefs.edit { putBoolean(DEEP_MODE_KEEPS_DND, value).apply() }

    /** When the running session ends on its own. 0 for a session started before sessions had a length. */
    var deepModeEndsAt: Long
        get() = prefs.getLong(DEEP_MODE_ENDS_AT, 0L)
        set(value) = prefs.edit { putLong(DEEP_MODE_ENDS_AT, value).apply() }

    /** The one line typed when the session started. */
    var deepModeGoal: String
        get() = prefs.getString(DEEP_MODE_GOAL, "").orEmpty()
        set(value) = prefs.edit { putString(DEEP_MODE_GOAL, value).apply() }

    /**
     * When the last session ran out of time, while home still offers to finish
     * it or add 10 minutes. 0 otherwise. Start, goal and end stay set meanwhile.
     */
    var deepModeTimeUpAt: Long
        get() = prefs.getLong(DEEP_MODE_TIME_UP_AT, 0L)
        set(value) = prefs.edit { putLong(DEEP_MODE_TIME_UP_AT, value).apply() }

    /** The apps deep mode blocks, picked in Settings > Focus. Null until picked, which means the usual list. */
    var deepModeBlockedApps: Set<String>?
        get() = if (prefs.contains(DEEP_MODE_BLOCKED_APPS)) prefs.getStringSet(DEEP_MODE_BLOCKED_APPS, emptySet()).orEmpty().toSet() else null
        set(value) = prefs.edit {
            if (value == null) remove(DEEP_MODE_BLOCKED_APPS) else putStringSet(DEEP_MODE_BLOCKED_APPS, value.toSortedSet())
        }

    /** The length deep mode's start sheet picks first. 0 until chosen. */
    var deepModeDefaultMinutes: Int
        get() = prefs.getInt(DEEP_MODE_DEFAULT_MINUTES, 0)
        set(value) = prefs.edit { putInt(DEEP_MODE_DEFAULT_MINUTES, value) }

    /** The day ("yyyy-MM-dd") the Tasks view last marked every task done. */
    var tasksAllDoneDay: String
        get() = prefs.getString(TASKS_ALL_DONE_DAY, "").orEmpty()
        set(value) = prefs.edit { putString(TASKS_ALL_DONE_DAY, value) }

    var drawerShortcutsEnabled: Boolean
        get() = prefs.getBoolean(DRAWER_SHORTCUTS_ENABLED, true)
        set(value) = prefs.edit { putBoolean(DRAWER_SHORTCUTS_ENABLED, value).apply() }

    var drawerShortcutScope: String
        get() = when (prefs.getString(DRAWER_SHORTCUT_SCOPE, SearchConfig.SHORTCUT_SCOPE_ALL).orEmpty()) {
            SearchConfig.SHORTCUT_SCOPE_SELECTED -> SearchConfig.SHORTCUT_SCOPE_SELECTED
            else -> SearchConfig.SHORTCUT_SCOPE_ALL
        }
        set(value) = prefs.edit {
            putString(
                DRAWER_SHORTCUT_SCOPE,
                if (value == SearchConfig.SHORTCUT_SCOPE_SELECTED) {
                    SearchConfig.SHORTCUT_SCOPE_SELECTED
                } else {
                    SearchConfig.SHORTCUT_SCOPE_ALL
                }
            ).apply()
        }

    /** Search types turned off in Settings > Search. Stored as the off set so new types start on. */
    var searchTypesOff: Set<SearchType>
        get() = prefs.getString(SEARCH_TYPES_OFF, "").orEmpty().split(',').mapNotNull { SearchType.from(it.trim()) }.toSet()
        set(value) = prefs.edit { putString(SEARCH_TYPES_OFF, value.map { it.id }.sorted().joinToString(",")) }

    var drawerShortcutDisabledPackages: Set<String>
        get() = prefs.getStringSet(DRAWER_SHORTCUT_DISABLED_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet(DRAWER_SHORTCUT_DISABLED_PACKAGES, value.toSortedSet()).apply() }

    var drawerShortcutEnabledPackages: Set<String>
        get() = prefs.getStringSet(DRAWER_SHORTCUT_ENABLED_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet(DRAWER_SHORTCUT_ENABLED_PACKAGES, value.toSortedSet()).apply() }

    /** Search orders results by what you open. Off: nothing is recorded and nothing learned is used. */
    var searchLearns: Boolean
        get() = prefs.getBoolean(SEARCH_LEARNS, true)
        set(value) = prefs.edit { putBoolean(SEARCH_LEARNS, value).apply() }

    /** The empty drawer shows only the few things you are likely to open next. */
    var searchSuggests: Boolean
        get() = prefs.getBoolean(SEARCH_SUGGESTS, false)
        set(value) = prefs.edit { putBoolean(SEARCH_SUGGESTS, value).apply() }

    /** Apps opened outside FTW count too, read from usage access. Needs that grant to do anything. */
    var searchCountsAllOpens: Boolean
        get() = prefs.getBoolean(SEARCH_COUNTS_ALL_OPENS, false)
        set(value) = prefs.edit { putBoolean(SEARCH_COUNTS_ALL_OPENS, value).apply() }

    /** What Enter does in search. Mirrored to `config.json`. */
    var searchEnterKey: EnterKey
        get() = EnterKey.from(prefs.getString(SEARCH_ENTER_KEY, null))
        set(value) = prefs.edit { putString(SEARCH_ENTER_KEY, value.id).apply() }

    /** Which "Try: …" example the search field shows next. App state, Prefs only. */
    var searchHintIndex: Int
        get() = prefs.getInt(SEARCH_HINT_INDEX, 0)
        set(value) = prefs.edit { putInt(SEARCH_HINT_INDEX, value).apply() }

    /** Usage ids (see UsageIds) listed first whenever they match. */
    var searchPinned: Set<String>
        get() = prefs.getStringSet(SEARCH_PINNED, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet(SEARCH_PINNED, value.toSortedSet()).apply() }

    /** Usage ids that never rise by usage and never show as suggestions. They still match. */
    var searchNeverSuggest: Set<String>
        get() = prefs.getStringSet(SEARCH_NEVER_SUGGEST, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet(SEARCH_NEVER_SUGGEST, value.toSortedSet()).apply() }

    var chatGptEnabled: Boolean
        get() = prefs.getBoolean(CHAT_GPT_ENABLED, false)
        set(value) = prefs.edit { putBoolean(CHAT_GPT_ENABLED, value).apply() }

    internal var assistantConversation: String
        get() = prefs.getString("ASSISTANT_CONVERSATION", "").orEmpty()
        set(value) = prefs.edit { putString("ASSISTANT_CONVERSATION", value) }

    /** "fast" or "chat"; see ChatGptConfig.assistantModel. */
    var assistantModel: String
        get() = prefs.getString("ASSISTANT_MODEL", "fast").takeIf { it == "chat" } ?: "fast"
        set(value) = prefs.edit { putString("ASSISTANT_MODEL", value) }

    var assistantSpeakAnswers: Boolean
        get() = prefs.getBoolean("ASSISTANT_SPEAK_ANSWERS", true)
        set(value) = prefs.edit { putBoolean("ASSISTANT_SPEAK_ANSWERS", value) }

    /**
     * Off, this phone only or on; see [AiMode]. Before the switch existed, chat
     * meant on and the old floating assistant switch meant this phone only.
     */
    var aiMode: AiMode
        get() = AiMode.from(prefs.getString(AI_MODE, null))
            ?: when {
                chatGptEnabled -> AiMode.ON
                prefs.getBoolean(LEGACY_ASSISTANT_ENABLED, false) -> AiMode.LOCAL
                else -> AiMode.OFF
            }
        set(value) = prefs.edit { putString(AI_MODE, value.id) }

    /** Data AI may not read (What AI can use). Stored as the off set so new scopes start on. */
    var aiScopesOff: Set<AiScope>
        get() = prefs.getString(AI_SCOPES_OFF, "").orEmpty().split(',').mapNotNull { AiScope.from(it.trim()) }.toSet()
        set(value) = prefs.edit { putString(AI_SCOPES_OFF, value.map { it.id }.sorted().joinToString(",")) }

    /** App state: the last request asked while signed out, offered again after Connect. */
    internal var assistantAskAgain: String
        get() = prefs.getString("ASSISTANT_ASK_AGAIN", "").orEmpty()
        set(value) = prefs.edit { putString("ASSISTANT_ASK_AGAIN", value) }

    var chatGptModel: String
        get() = prefs.getString(CHAT_GPT_MODEL, "gpt-5.6-terra").orEmpty()
            .ifBlank { "gpt-5.6-terra" }
        set(value) = prefs.edit {
            putString(CHAT_GPT_MODEL, value.ifBlank { "gpt-5.6-terra" }).apply()
        }

    var chatGptReasoningEffort: String
        get() = when (prefs.getString(CHAT_GPT_REASONING_EFFORT, "medium").orEmpty().lowercase()) {
            "none" -> "none"
            "minimal" -> "minimal"
            "low" -> "low"
            "high" -> "high"
            "xhigh" -> "xhigh"
            "max" -> "max"
            "ultra" -> "ultra"
            else -> "medium"
        }
        set(value) = prefs.edit {
            putString(
                CHAT_GPT_REASONING_EFFORT,
                when (value.lowercase()) {
                    "none" -> "none"
                    "minimal" -> "minimal"
                    "low" -> "low"
                    "high" -> "high"
                    "xhigh" -> "xhigh"
                    "max" -> "max"
                    "ultra" -> "ultra"
                    else -> "medium"
                },
            ).apply()
        }

    var chatGptBotName: String
        get() = prefs.getString(CHAT_GPT_BOT_NAME, "Ponshi").orEmpty().trim().take(40).ifBlank { "Ponshi" }
        set(value) = prefs.edit {
            putString(CHAT_GPT_BOT_NAME, value.trim().take(40).ifBlank { "Ponshi" }).apply()
        }

    var chatGptPersonaPreset: String
        get() = prefs.getString(CHAT_GPT_PERSONA_PRESET, "ponshi").orEmpty().lowercase()
        set(value) = prefs.edit { putString(CHAT_GPT_PERSONA_PRESET, value.lowercase()).apply() }

    var chatGptCustomPersona: String
        get() = prefs.getString(CHAT_GPT_CUSTOM_PERSONA, "").orEmpty().trim().take(500)
        set(value) = prefs.edit { putString(CHAT_GPT_CUSTOM_PERSONA, value.trim().take(500)).apply() }

    var chatGptUserName: String
        get() = prefs.getString(CHAT_GPT_USER_NAME, "").orEmpty().trim().take(60)
        set(value) = prefs.edit { putString(CHAT_GPT_USER_NAME, value.trim().take(60)).apply() }

    /** Four-digit birth year the user gave during Meet Your Bot; 0 means unknown or skipped. */
    var chatGptUserBirthYear: Int
        get() = prefs.getInt(CHAT_GPT_USER_BIRTH_YEAR, 0).takeIf { it in 1900..2100 } ?: 0
        set(value) = prefs.edit {
            putInt(CHAT_GPT_USER_BIRTH_YEAR, value.takeIf { it in 1900..2100 } ?: 0).apply()
        }

    var chatGptPersonaOnboardingDone: Boolean
        get() = prefs.getBoolean(CHAT_GPT_PERSONA_ONBOARDING_DONE, false)
        set(value) = prefs.edit { putBoolean(CHAT_GPT_PERSONA_ONBOARDING_DONE, value).apply() }

    /** Saved chats on this device no longer hold raw tool outputs (C20). Device state, not backed up. */
    var chatToolOutputsStripped: Boolean
        get() = prefs.getBoolean(CHAT_TOOL_OUTPUTS_STRIPPED, false)
        set(value) = prefs.edit { putBoolean(CHAT_TOOL_OUTPUTS_STRIPPED, value).apply() }

    /** The chat's + explainer for Camera and Photos was answered (Turn on or Not now). Device state, not backed up. */
    var chatCameraRowAsked: Boolean
        get() = prefs.getBoolean(CHAT_CAMERA_ROW_ASKED, false)
        set(value) = prefs.edit { putBoolean(CHAT_CAMERA_ROW_ASKED, value).apply() }

    // ── Google Drive backup ──────────────────────────────────────────────────
    // All of these are device-local state and are deny-listed by PrefsCodec:
    // restoring another device's backup bookkeeping would make this device
    // think it had already uploaded what it hasn't.

    /** Signed-in Drive account, read from `/about`. Blank means signed out. */
    var driveAccountEmail: String
        get() = prefs.getString(DRIVE_ACCOUNT_EMAIL, "").orEmpty()
        set(value) = prefs.edit { putString(DRIVE_ACCOUNT_EMAIL, value).apply() }

    var backupDailyEnabled: Boolean
        get() = prefs.getBoolean(BACKUP_DAILY_ENABLED, true)
        set(value) = prefs.edit { putBoolean(BACKUP_DAILY_ENABLED, value).apply() }

    /** One of [BACKUP_STATUS_IDLE], `..._RUNNING`, `..._OK`, `..._ERROR`. */
    var backupStatus: String
        get() = prefs.getString(BACKUP_STATUS, BACKUP_STATUS_IDLE).orEmpty()
        set(value) = prefs.edit { putString(BACKUP_STATUS, value).apply() }

    var backupProgressPercent: Int
        get() = prefs.getInt(BACKUP_PROGRESS_PERCENT, 0)
        set(value) = prefs.edit { putInt(BACKUP_PROGRESS_PERCENT, value).apply() }

    var backupLastAt: Long
        get() = prefs.getLong(BACKUP_LAST_AT, 0L)
        set(value) = prefs.edit { putLong(BACKUP_LAST_AT, value).apply() }

    var backupLastSizeBytes: Long
        get() = prefs.getLong(BACKUP_LAST_SIZE_BYTES, 0L)
        set(value) = prefs.edit { putLong(BACKUP_LAST_SIZE_BYTES, value).apply() }

    var backupLastError: String
        get() = prefs.getString(BACKUP_LAST_ERROR, "").orEmpty()
        set(value) = prefs.edit { putString(BACKUP_LAST_ERROR, value).apply() }

    /** SHA-256 of the last uploaded archive; lets an unchanged day skip the network. */
    var backupLastContentHash: String
        get() = prefs.getString(BACKUP_LAST_CONTENT_HASH, "").orEmpty()
        set(value) = prefs.edit { putString(BACKUP_LAST_CONTENT_HASH, value).apply() }

    var backupLastDriveFileId: String
        get() = prefs.getString(BACKUP_LAST_DRIVE_FILE_ID, "").orEmpty()
        set(value) = prefs.edit { putString(BACKUP_LAST_DRIVE_FILE_ID, value).apply() }

    /**
     * Day of the last successful backup, as `year * 1000 + dayOfYear`. Answers
     * "has today been backed up?" so a device that was off or flat at 3am can
     * catch up rather than waiting for tomorrow.
     */
    var backupLastSuccessDay: Int
        get() = prefs.getInt(BACKUP_LAST_SUCCESS_DAY, 0)
        set(value) = prefs.edit { putInt(BACKUP_LAST_SUCCESS_DAY, value).apply() }

    fun isDrawerShortcutAllowed(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return when (drawerShortcutScope) {
            SearchConfig.SHORTCUT_SCOPE_SELECTED -> drawerShortcutEnabledPackages.contains(packageName)
            else -> !drawerShortcutDisabledPackages.contains(packageName)
        }
    }

    fun setDrawerShortcutAllowed(packageName: String, allowed: Boolean) {
        val normalizedPackage = packageName.trim()
        if (normalizedPackage.isBlank()) return
        when (drawerShortcutScope) {
            SearchConfig.SHORTCUT_SCOPE_SELECTED -> {
                val enabledPackages = drawerShortcutEnabledPackages.toMutableSet()
                if (allowed) enabledPackages.add(normalizedPackage) else enabledPackages.remove(normalizedPackage)
                drawerShortcutEnabledPackages = enabledPackages
            }

            else -> {
                val disabledPackages = drawerShortcutDisabledPackages.toMutableSet()
                if (allowed) disabledPackages.remove(normalizedPackage) else disabledPackages.add(normalizedPackage)
                drawerShortcutDisabledPackages = disabledPackages
            }
        }
    }

    companion object {
        const val AGENT_POINTER = "AGENT_POINTER"
        const val DEV_MODE = "DEV_MODE"
        const val DEV_APPS = "DEV_APPS"
        const val DEV_SHELL = "DEV_SHELL"
        const val DEV_SHELL_PAIRED = "DEV_SHELL_PAIRED"
        const val DEV_DISPLAY = "DEV_DISPLAY"
        const val DEV_MULTI_DISPLAY = "DEV_MULTI_DISPLAY"
        const val BACKGROUND_RUNS = "BACKGROUND_RUNS"
        const val DEV_SWITCHES = "DEV_SWITCHES"
        const val DEV_SWITCHES_FILE = "dev_switches"
        const val BACKUP_STATUS_IDLE = "idle"
        const val BACKUP_STATUS_RUNNING = "running"
        const val BACKUP_STATUS_OK = "ok"
        const val BACKUP_STATUS_ERROR = "error"
        const val HIDE_NOTIFICATIONS_DURING_DND = "HIDE_NOTIFICATIONS_DURING_DND"
        const val NOTIFICATIONS_ONLY_IN_SHADE = "NOTIFICATIONS_ONLY_IN_SHADE"
        const val APP_LOCK_ENABLED = "APP_LOCK_ENABLED"
        const val APP_LOCK_PACKAGES = "APP_LOCK_PACKAGES"
        const val AI_MODE = "AI_MODE"
        const val LEGACY_ASSISTANT_ENABLED = "ASSISTANT_ENABLED"
        const val AI_SCOPES_OFF = "AI_SCOPES_OFF"
        const val SEARCH_TYPES_OFF = "SEARCH_TYPES_OFF"
        const val SHARE_USAGE = "SHARE_USAGE"
        const val UPDATE_AUTO_CHECK = "UPDATE_AUTO_CHECK"
        const val DEEP_MODE_BLOCKED_APPS = "DEEP_MODE_BLOCKED_APPS"
        const val DEEP_MODE_DEFAULT_MINUTES = "DEEP_MODE_DEFAULT_MINUTES"
        const val COMPANION_ENABLED = "COMPANION_ENABLED"
        const val COMPANION_NOTIFICATIONS = "COMPANION_NOTIFICATIONS"
        const val COMPANION_NOTIFICATIONS_OFF = "COMPANION_NOTIFICATIONS_OFF"
        const val COMPANION_CALLS = "COMPANION_CALLS"
        const val COMPANION_PHOTOS = "COMPANION_PHOTOS"
        const val COMPANION_SCREEN_TIME = "COMPANION_SCREEN_TIME"
        const val COMPANION_NEARBY = "COMPANION_NEARBY"
        const val COMPANION_FILES = "COMPANION_FILES"
        const val COMPANION_TEXTS = "COMPANION_TEXTS"
        const val COMPANION_CALL_LOG = "COMPANION_CALL_LOG"
        const val COMPANION_CLIPBOARD = "COMPANION_CLIPBOARD"
        const val AGENT_ACTIVITY = "AGENT_ACTIVITY"
        const val LIVE_UPDATES_PROMPT_DONE = "LIVE_UPDATES_PROMPT_DONE"
        const val LIVE_UPDATES_REFUSED = "LIVE_UPDATES_REFUSED"
        const val COMPANION_CONTROL = "COMPANION_CONTROL"
        const val COMPANION_CONTROL_CONSENT = "COMPANION_CONTROL_CONSENT"
        const val COMPANION_DND_SYNC = "COMPANION_DND_SYNC"
        const val COMPANION_NOTIFY_DURING_DND = "COMPANION_NOTIFY_DURING_DND"
        const val COMPANION_CAMERA = "COMPANION_CAMERA"

        const val OPEN_COUNT_PREFIX = "open_count_"
        const val TIME_BUCKET_PREFIX = "tb_"

        /**
         * The old per-app usage counters (see takeLegacyUsageCounters). Their
         * keys hold the package name, so they contain a dot like rename keys
         * do; listeners that react to dotted keys must skip them while they
         * are removed.
         */
        fun isUsageCounterKey(key: String): Boolean =
            key.startsWith(OPEN_COUNT_PREFIX) || key.startsWith(TIME_BUCKET_PREFIX)
    }
}
