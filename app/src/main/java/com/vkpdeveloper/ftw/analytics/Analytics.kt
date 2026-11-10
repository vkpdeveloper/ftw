package com.vkpdeveloper.ftw.analytics

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.posthog.PersonProfiles
import com.posthog.PostHog
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Anonymous usage stats, sent to PostHog. The whole event schema lives here.
 *
 * Privacy rules:
 *  - A random install id only. Never identify(), no person profiles, the
 *    project discards IP addresses, no location is looked up from them, and
 *    the SDK's device name, model, carrier and user agent are stripped by
 *    [allowed].
 *  - Properties are enum ids, counts, booleans and durations. Never typed
 *    text, AI prompts or replies, search queries, contacts, messages,
 *    notification content, money amounts, installed app packages or link
 *    URLs. The typed API below only takes enums and numbers, and [allowed]
 *    drops any property key that is not listed in [PROPERTY_KEYS].
 *  - No session replay, no screen views, no autocapture.
 *  - Off ([Prefs.shareUsage] false, Settings > System) shuts the SDK down at
 *    once and nothing more is sent. It is read before the SDK starts.
 *
 * Events
 *  - `app_opened`: ftw came to the front, at most once per [OPEN_GAP_MS].
 *  - `features_snapshot`: at most once per local day, which features are on.
 *    Properties are listed in [FeatureSnapshot].
 *  - `feature_used`: `feature` ([Feature]), `source` ([Source]), `first_use`.
 *  - `settings_opened`: `section` (a settings page id).
 *  - `ai_request`: `surface` (assistant, chat), `input` (voice, typed),
 *    `runtime` (on_device, cloud), `outcome` ([AiOutcome]), `tools` (tool
 *    names, never arguments), `tool_count`, `duration_ms`.
 *  - `deep_mode_ended`: `minutes`.
 */
object Analytics {

    enum class Feature {
        APP_OPEN, CONTACT_CALL, CALL_NUMBER, WHATSAPP, CALCULATOR, CURRENCY, TIMEZONE, DATE_MATH,
        DEVICE_SETTING, SYSTEM_COMMAND, APP_SHORTCUT, PINNED_SHORTCUT, LINK, CLIPBOARD,
        SUBSCRIPTIONS, QUICK_LOG, SPEND_LOG, WEB_SEARCH, APP_ALIAS, APP_RENAME, ESSENTIALS,
        CHAT, CHAT_HISTORY, ASSISTANT, CAPTURE, DEEP_MODE, HABIT_DONE, TASK_ADD, TASK_DONE,
        PROFILE_SWITCH, NOW_PLAYING, OTP_COPY, DOUBLE_TAP_LOCK, NOTIFICATIONS_PULL, APP_LOCK;

        val id = name.lowercase()
    }

    /** Where a feature was reached from. */
    enum class Source {
        SEARCH, HOME, SETTINGS, ASSISTANT, CHAT, OVER_APPS, QUICK_TILE, NOTIFICATION;

        val id = name.lowercase()
    }

    enum class AiSurface { ASSISTANT, CHAT }
    enum class AiInput { VOICE, TYPED }
    enum class AiRuntime { ON_DEVICE, CLOUD }
    enum class AiOutcome { SUCCESS, FAILED, TIMEOUT, CANCELLED, SIGNED_OUT, LIMIT }

    /** Where events go. Swapped in tests so nothing touches the network. */
    @VisibleForTesting
    internal interface Backend {
        fun start(context: Context)
        fun stop()
        fun capture(event: String, properties: Map<String, Any>)
    }

    private object PostHogBackend : Backend {
        override fun start(context: Context) {
            val config = PostHogAndroidConfig(BuildConfig.POSTHOG_PROJECT_KEY, BuildConfig.POSTHOG_HOST).apply {
                captureApplicationLifecycleEvents = false
                captureDeepLinks = false
                captureScreenViews = false
                capturePushNotificationSubscriptions = false
                capturePushNotificationOpened = false
                sessionReplay = false
                personProfiles = PersonProfiles.NEVER
                setDefaultPersonProperties = false
                preloadFeatureFlags = false
                sendFeatureFlagEvent = false
                remoteConfig = false
                // Prefs is the only record of consent; the SDK must not keep its own.
                persistOptOut = false
                debug = BuildConfig.DEBUG
                addBeforeSend { event ->
                    event.properties?.let { props ->
                        props.keys.retainAll(::isAllowedKey)
                        // The server would otherwise look up city, postcode and coordinates from the IP.
                        props[GEOIP_DISABLE] = true
                    }
                    event
                }
            }
            PostHogAndroid.setup(context, config)
        }

        override fun stop() {
            PostHog.optOut()
            PostHog.close()
        }

        override fun capture(event: String, properties: Map<String, Any>) {
            PostHog.capture(event = event, properties = properties)
        }
    }

    private const val TAG = "Analytics"
    const val OPEN_GAP_MS = 30 * 60 * 1000L

    /** Our own property keys. Anything else we pass is dropped. */
    private val PROPERTY_KEYS = setOf(
        "feature", "source", "first_use", "section",
        "surface", "input", "runtime", "outcome", "tools", "tool_count", "duration_ms",
        "minutes",
    ) + FeatureSnapshot.KEYS

    /** What the SDK adds that we keep: app and OS version, and the PostHog bookkeeping. */
    private val SDK_KEYS = setOf(
        "\$app_version", "\$app_build", "\$os_name", "\$os_version", "\$device_type",
        "\$lib", "\$lib_version", "\$locale", "\$timezone", "\$is_emulator",
        "\$process_person_profile", "\$session_id", "\$window_id",
    )

    private const val GEOIP_DISABLE = "\$geoip_disable"

    private val TOOL_NAME =Regex("^[a-z][a-z0-9_]{0,47}$")

    @VisibleForTesting
    internal var backend: Backend = PostHogBackend

    /** The switch as last applied. SDK calls follow it in order on [serial], off the main thread. */
    @Volatile private var running = false
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One at a time and in order, so events sent while the SDK is still
    // starting are captured after it is up, and none after it stops.
    // Tests swap in Dispatchers.Unconfined to see calls at once.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @VisibleForTesting
    internal var serial: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // Held here: SharedPreferences keeps its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.SHARE_USAGE) apply(Prefs(app).shareUsage)
    }

    /**
     * From Application.onCreate. Reads the switch on the spot, so an off
     * install never starts the SDK; the SDK itself starts in the background.
     */
    fun start(context: Context) {
        app = context.applicationContext
        apply(Prefs(app).shareUsage)
        app.getSharedPreferences("com.vkpdeveloper.ftw", 0).registerOnSharedPreferenceChangeListener(listener)
    }

    @Synchronized
    private fun apply(on: Boolean) {
        if (on == running) return
        running = on
        scope.launch(serial) {
            runCatching { if (on) backend.start(app) else backend.stop() }
                .onFailure { Log.w(TAG, "Could not ${if (on) "start" else "stop"} analytics", it) }
        }
    }

    /** ftw came to the front. Sends app_opened at most every 30 minutes and the daily snapshot. */
    fun appOpened(context: Context) {
        if (!running) return
        val prefs = Prefs(context)
        val now = System.currentTimeMillis()
        if (now - prefs.analyticsLastOpenAt < OPEN_GAP_MS) return
        prefs.analyticsLastOpenAt = now
        send("app_opened", emptyMap())
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
        if (prefs.analyticsSnapshotDay == today) return
        prefs.analyticsSnapshotDay = today
        val appContext = context.applicationContext
        scope.launch {
            runCatching { FeatureSnapshot.collect(appContext) }
                .onSuccess { send("features_snapshot", it) }
                .onFailure { Log.w(TAG, "Snapshot failed", it) }
        }
    }

    /** One use of a feature. The first one ever is marked, with where it was reached from. */
    fun use(context: Context, feature: Feature, source: Source) {
        if (!running) return
        val prefs = Prefs(context)
        val seen = prefs.analyticsFeaturesSeen
        val first = feature.id !in seen
        if (first) prefs.analyticsFeaturesSeen = seen + feature.id
        send("feature_used", mapOf("feature" to feature.id, "source" to source.id, "first_use" to first))
    }

    fun settingsOpened(section: String) {
        send("settings_opened", mapOf("section" to section.lowercase()))
    }

    /** One AI request, start to finish. [tools] are tool names only; anything that isn't one is dropped. */
    fun aiRequest(
        surface: AiSurface,
        input: AiInput,
        runtime: AiRuntime,
        outcome: AiOutcome,
        tools: Collection<String>,
        durationMs: Long,
    ) {
        val names = tools.filter { TOOL_NAME.matches(it) }.distinct()
        send(
            "ai_request",
            mapOf(
                "surface" to surface.name.lowercase(),
                "input" to input.name.lowercase(),
                "runtime" to runtime.name.lowercase(),
                "outcome" to outcome.name.lowercase(),
                "tools" to names,
                "tool_count" to names.size,
                "duration_ms" to durationMs.coerceAtLeast(0),
            ),
        )
    }

    fun deepModeEnded(minutes: Int) {
        send("deep_mode_ended", mapOf("minutes" to minutes.coerceAtLeast(0)))
    }

    private fun send(event: String, properties: Map<String, Any>) {
        if (!running) return
        val sent = allowed(properties)
        scope.launch(serial) {
            runCatching { backend.capture(event, sent) }
                .onFailure { Log.w(TAG, "Capture failed", it) }
        }
    }

    @VisibleForTesting
    internal fun allowed(properties: Map<String, Any>): Map<String, Any> = properties.filterKeys(::isAllowedKey)

    private fun isAllowedKey(key: String) = key in PROPERTY_KEYS || key in SDK_KEYS
}
