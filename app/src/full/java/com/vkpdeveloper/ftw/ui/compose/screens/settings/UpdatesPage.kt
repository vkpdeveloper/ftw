package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.GlassCapsuleButtons
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.update.AppUpdater
import com.vkpdeveloper.ftw.update.AppUpdater.State
import com.vkpdeveloper.ftw.update.ReleaseNotes
import com.vkpdeveloper.ftw.update.UpdateManifest
import com.vkpdeveloper.ftw.update.UpdateProblem
import com.vkpdeveloper.ftw.update.UpdateVersion

/** Settings > Updates on the root page: this version, or the new one once there is one. */
@Composable
internal fun UpdatesRow(onClick: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppUpdater.restore(context) }
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    val newer = newerManifest(state)
    NavRow(
        stringResource(R.string.updates_title),
        value = if (newer != null) stringResource(R.string.updates_new, newer.version) else BuildConfig.VERSION_NAME,
        onClick = onClick,
    )
}

/**
 * Settings > Updates (full build): this version and the latest, one status
 * panel with the one thing to do next, what's new, and the automatic switch.
 * [installNow] comes from the update notification: install, downloading
 * first if the APK isn't here yet.
 */
@Composable
internal fun UpdatesPage(prefs: Prefs, onBack: () -> Unit, installNow: Boolean, onInstallStarted: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppUpdater.restore(context) }
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(prefs.updateAutoCheck) }
    var askUnknownApps by rememberSaveable { mutableStateOf(false) }
    var inAndroidSettings by rememberSaveable { mutableStateOf(false) }
    var installWhenReady by rememberSaveable { mutableStateOf(false) }
    val latest = remember(state) { AppUpdater.latest(context) }

    fun install() {
        if (AppUpdater.canInstallPackages(context)) AppUpdater.install(context) else askUnknownApps = true
    }

    LaunchedEffect(installNow) {
        if (!installNow) return@LaunchedEffect
        onInstallStarted()
        val now = AppUpdater.state.value
        val downloaded = now is State.Ready || (now is State.Failed && now.ready)
        val needsDownload = now is State.Available || (now is State.Failed && !now.ready && now.manifest != null)
        if (downloaded) install()
        if (needsDownload) AppUpdater.downloadNow(context)
        installWhenReady = needsDownload || now is State.Downloading
    }
    // From the notification: once the download is done and checked, straight on to Android's installer.
    LaunchedEffect(state, installWhenReady) {
        if (!installWhenReady) return@LaunchedEffect
        if (state is State.Available || state is State.Downloading || state == State.Checking) return@LaunchedEffect
        installWhenReady = false
        if (state is State.Ready) install()
    }
    // Back from Android's "Install unknown apps": carry on with the install the person started.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!inAndroidSettings) return@LifecycleEventEffect
        inAndroidSettings = false
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ PermissionFlowGuard.end() }, 3_000)
        if (AppUpdater.canInstallPackages(context)) {
            askUnknownApps = false
            AppUpdater.install(context)
        }
    }
    if (askUnknownApps) {
        UnknownAppsSheet(
            onOpen = {
                inAndroidSettings = true
                PermissionFlowGuard.begin()
                runCatching { context.startActivity(AppUpdater.unknownAppsSettings(context).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure {
                        inAndroidSettings = false
                        PermissionFlowGuard.end()
                    }
            },
            onDismiss = { askUnknownApps = false },
        )
    }

    SettingsPage(title = stringResource(R.string.updates_title), onBack = onBack) {
        SettingsCard {
            ValueRow(stringResource(R.string.updates_this_phone), BuildConfig.VERSION_NAME)
            ValueRow(stringResource(R.string.updates_latest), latest?.version ?: "—", strong = newerManifest(state) != null)
        }
        StatusPanel(
            state = state,
            onCheck = { AppUpdater.checkNow(context) },
            onDownload = { AppUpdater.downloadNow(context) },
            onInstall = { install() },
        )
        val notes = remember(latest) { latest?.let { ReleaseNotes.plain(it.notes) }.orEmpty() }
        if (notes.isNotBlank()) {
            SettingsCard(label = stringResource(R.string.updates_whats_new)) {
                FtwText(
                    text = notes,
                    style = subStyle(),
                    color = dimInk(0.7f, 0.85f),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                )
            }
        }
        if (AppUpdater.selfUpdating) {
            SettingsCard {
                SwitchRow(stringResource(R.string.updates_auto), auto, subtitle = stringResource(R.string.updates_auto_sub)) {
                    auto = it
                    AppUpdater.setAutomatic(context, it)
                }
            }
        }
    }
}

/** The version this state offers, when it is newer than this one. */
private fun newerManifest(state: State): UpdateManifest? = when (state) {
    is State.Available -> state.manifest
    is State.Downloading -> state.manifest
    is State.Ready -> state.manifest
    is State.Installing -> state.manifest
    is State.Failed -> state.manifest
    else -> null
}?.takeIf { UpdateVersion.isNewer(it.version, BuildConfig.VERSION_NAME) }

/** One big mark, a line or two, and the one button for what comes next. */
@Composable
private fun StatusPanel(state: State, onCheck: () -> Unit, onDownload: () -> Unit, onInstall: () -> Unit) {
    val context = LocalContext.current
    val checkLabel = stringResource(R.string.updates_check)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .cardSurface()
            .padding(18.dp),
    ) {
        when (state) {
            State.Idle -> {
                StatusLine("↻", stringResource(R.string.updates_app_version, BuildConfig.VERSION_NAME))
                PanelButton { SolidButton(checkLabel, onClick = onCheck) }
            }
            State.NotSelfUpdating -> {
                StatusLine("–", stringResource(R.string.updates_dev_build))
            }
            State.Checking -> {
                StatusLine("…", stringResource(R.string.updates_checking))
                PanelButton { SolidButton(stringResource(R.string.updates_checking), enabled = false, onClick = {}) }
            }
            State.UpToDate -> {
                StatusLine("✓", stringResource(R.string.updates_up_to_date), stringResource(R.string.updates_app_version, BuildConfig.VERSION_NAME))
                PanelButton { GhostButton(stringResource(R.string.updates_check_again), onClick = onCheck) }
            }
            is State.Available -> {
                StatusLine(
                    "↓",
                    stringResource(R.string.updates_available, state.manifest.version),
                    Formatter.formatShortFileSize(context, state.manifest.apkSize),
                )
                PanelButton { SolidButton(stringResource(R.string.updates_download), onClick = onDownload) }
            }
            is State.Downloading -> {
                StatusLine("↓", stringResource(R.string.updates_downloading, state.percent))
                Spacer(Modifier.height(14.dp))
                ProgressBar(state.percent / 100f, height = 6.dp)
            }
            is State.Ready -> {
                StatusLine("↑", stringResource(R.string.updates_ready), stringResource(R.string.updates_app_version, state.manifest.version))
                PanelButton { SolidButton(stringResource(R.string.updates_install), onClick = onInstall) }
            }
            is State.Installing -> {
                StatusLine("↑", stringResource(R.string.updates_installing), stringResource(R.string.updates_installing_sub))
            }
            is State.Failed -> {
                StatusLine("!", problemText(state.problem))
                val retry = when {
                    state.ready -> onInstall
                    state.manifest != null -> onDownload
                    else -> onCheck
                }
                PanelButton { GhostButton(stringResource(R.string.updates_try_again), onClick = retry) }
            }
        }
    }
}

@Composable
private fun PanelButton(button: @Composable () -> Unit) {
    Spacer(Modifier.height(16.dp))
    button()
}

/** [mark] in a round badge, then the headline and an optional dim line. */
@Composable
private fun StatusLine(mark: String, headline: String, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(raisedColor())
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            FtwText(text = mark, style = FtwTheme.typography.textMedium)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            FtwText(text = headline, style = rowStyle().copy(fontWeight = FtwTheme.typography.textSmallBold.fontWeight))
            if (detail != null) {
                Spacer(Modifier.height(2.dp))
                FtwText(text = detail, style = subStyle(), color = dimInk(0.5f, 0.75f))
            }
        }
    }
}

@Composable
private fun problemText(problem: UpdateProblem): String = stringResource(
    when (problem) {
        UpdateProblem.NETWORK -> R.string.updates_problem_network
        UpdateProblem.SERVER -> R.string.updates_problem_server
        UpdateProblem.STORAGE -> R.string.updates_problem_storage
        UpdateProblem.CHECKSUM -> R.string.updates_problem_checksum
        UpdateProblem.UNREADABLE -> R.string.updates_problem_unreadable
        UpdateProblem.PACKAGE -> R.string.updates_problem_package
        UpdateProblem.SIGNATURE -> R.string.updates_problem_signature
        UpdateProblem.NOT_NEWER -> R.string.updates_problem_not_newer
        UpdateProblem.INSTALL -> R.string.updates_problem_install
        UpdateProblem.BUSY -> R.string.updates_problem_busy
    },
)

/**
 * Once, before the first install: Android needs "Install unknown apps" on
 * for CalmOS. A drawing of that page shows which switch, then it opens there.
 */
@Composable
private fun UnknownAppsSheet(onOpen: () -> Unit, onDismiss: () -> Unit) {
    val app = stringResource(R.string.app_name)
    val notNow = stringResource(R.string.updates_not_now)
    val open = stringResource(R.string.updates_allow_open)
    FtwSheet(onDismiss = onDismiss, title = stringResource(R.string.updates_allow_title)) {
        SheetText(stringResource(R.string.updates_allow_body))
        Spacer(Modifier.height(14.dp))
        InstallUnknownAppsPicture(
            app = app,
            screen = stringResource(R.string.updates_allow_screen),
            toggle = stringResource(R.string.updates_allow_toggle),
        )
        if (isGlass) GlassCapsuleButtons(ghost = notNow, solid = open, onGhost = onDismiss, onSolid = onOpen)
        else PopupButtons(ghost = notNow, solid = open, onGhost = onDismiss, onSolid = onOpen)
    }
}
