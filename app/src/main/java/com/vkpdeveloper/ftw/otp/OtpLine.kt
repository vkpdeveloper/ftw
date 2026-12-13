package com.vkpdeveloper.ftw.otp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.gesture.SwipeAway
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SwitchRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** Height of the line, still a full tap target for Copy. */
private val OTP_LINE_HEIGHT = 44.dp

private val GAP = 10.dp
private const val BRAND_ALPHA = 0.55f

/** The code home should show right now, or null. Hides itself when its time is up. */
@Composable
fun rememberHomeOtp(): HomeOtp? {
    val context = LocalContext.current
    val home by remember(context) { OtpOnHome.current(context) }.collectAsState()
    // Timers stop while the phone sleeps, and the setting can change while home is away.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { OtpOnHome.refresh(context) }
    LaunchedEffect(home) {
        val shown = home ?: return@LaunchedEffect
        while (System.currentTimeMillis() < shown.hidesAt) delay(shown.hidesAt - System.currentTimeMillis())
        OtpOnHome.refresh(context)
    }
    return home
}

/** "HDFC   482913   Copy": one quiet line at the top of home. */
@Composable
fun OtpLine(home: HomeOtp?, visible: Boolean, modifier: Modifier = Modifier) {
    // No pill over home, whichever view is up: the code waits on this line.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val inFront = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    DisposableEffect(inFront) {
        val owner = Any()
        if (inFront) OtpOverApps.homeInFront(owner)
        onDispose { OtpOverApps.homeLeft(owner) }
    }
    // Kept so the line can fade out with its words still on it.
    var last by remember { mutableStateOf(home) }
    if (home != null) last = home
    AnimatedVisibility(
        visible = visible && home != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val shown = last ?: return@AnimatedVisibility
        val otp = shown.otp
        val context = LocalContext.current
        SwipeAway(key = shown, onDismiss = { OtpOnHome.dismiss() }) {
            OtpRow(
                otp = otp,
                onCopy = {
                    com.vkpdeveloper.ftw.analytics.Analytics.use(context, com.vkpdeveloper.ftw.analytics.Analytics.Feature.OTP_COPY, com.vkpdeveloper.ftw.analytics.Analytics.Source.HOME)
                    OtpOnHome.copy(context, otp)
                },
                // The extra start evens out the padding inside Copy, so the words sit centred.
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp + GAP, end = 20.dp),
                arrangement = Arrangement.Center,
            )
        }
    }
}

/** Home's line on a pill of FTW's background, for over other apps. */
@Composable
fun OtpPill(otp: Otp, onCopy: () -> Unit) {
    val ink = FtwTheme.colors.primary
    OtpRow(
        otp = otp,
        onCopy = onCopy,
        modifier = Modifier
            .widthIn(max = LocalConfiguration.current.screenWidthDp.dp - 32.dp)
            .clip(CircleShape)
            .background(FtwTheme.colors.primaryInverse)
            .border(1.dp, ink.copy(alpha = 0.2f), CircleShape)
            // Copy's own padding makes up the rest of the end.
            .padding(start = 16.dp, end = 16.dp - GAP),
    )
}

@Composable
private fun OtpRow(
    otp: Otp,
    onCopy: () -> Unit,
    modifier: Modifier,
    arrangement: Arrangement.Horizontal = Arrangement.Start,
) {
    val ink = FtwTheme.colors.primary
    val base = FtwTheme.typography.textSmall
    // Brand and Copy sit a step below Now playing; the code matches its title.
    val style = base.copy(fontSize = base.fontSize * 0.8f)
    val codeStyle = base.copy(fontSize = base.fontSize * 0.9f, fontWeight = FontWeight.SemiBold)
    Row(
        modifier = modifier.height(OTP_LINE_HEIGHT),
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        otp.brand?.let { brand ->
            FtwText(
                text = brand,
                style = style,
                color = ink,
                alpha = BRAND_ALPHA,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(GAP))
        }
        FtwText(text = otp.code, style = codeStyle, color = ink, maxLines = 1)
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .clip(CircleShape)
                .clickable(onClickLabel = "Copy code", role = Role.Button, onClick = onCopy)
                .padding(horizontal = GAP),
            contentAlignment = Alignment.Center,
        ) {
            FtwText(text = "Copy", style = style, color = ink, maxLines = 1)
        }
    }
}

/**
 * The Settings switch, for home and over other apps. Codes come from SMS, so
 * turning it on without SMS access asks for it first, and the setting turns
 * on only once access is there when the user comes back. Then it asks to
 * display over other apps; without that, codes show on home only.
 */
@Composable
fun ShowCodesRow(prefs: Prefs, onEnable: EnableCapability, subtitle: String? = null) {
    val context = LocalContext.current
    fun smsOn() = PermissionStatus.isSmsGranted(context)
    var on by remember { mutableStateOf(prefs.glanceShowCodes && smsOn()) }
    var asked by remember { mutableStateOf(false) }
    fun switchOn() {
        prefs.glanceShowCodes = true
        on = true
        if (!PermissionStatus.isOverlayGranted(context)) {
            onEnable(PermissionStatus.Capability.OVERLAY, "So new codes can show over the app you're in. Without it, they show on home only.")
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (asked && smsOn()) switchOn()
        asked = false
    }
    SwitchRow("Sign-in codes", on, subtitle = subtitle) { wantsOn ->
        when {
            wantsOn && !smsOn() -> {
                asked = true
                onEnable(PermissionStatus.Capability.SMS, "To show sign-in codes, CalmOS reads them from your texts.")
            }
            wantsOn -> switchOn()
            else -> {
                prefs.glanceShowCodes = false
                on = false
                OtpOnHome.clear(context)
            }
        }
    }
}
