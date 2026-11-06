package com.vkpdeveloper.ftw.otp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SwitchRow
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** Height of the line, a full tap target for Copy. */
private val OTP_LINE_HEIGHT = 48.dp

private val GAP = 12.dp
private const val BRAND_ALPHA = 0.55f

/** The code home should show right now, or null. Hides itself when its ten minutes are up. */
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

/** "HDFC   482913   Copy": one quiet line above the dock. */
@Composable
fun OtpLine(home: HomeOtp?, visible: Boolean, modifier: Modifier = Modifier) {
    // Kept so the line can fade out with its words still on it.
    var last by remember { mutableStateOf(home) }
    if (home != null) last = home
    AnimatedVisibility(
        visible = visible && home != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val otp = last?.otp ?: return@AnimatedVisibility
        val context = LocalContext.current
        val ink = FtwTheme.colors.primary
        val style = FtwTheme.typography.textSmall
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OTP_LINE_HEIGHT)
                // The extra start evens out the padding inside Copy, so the words sit centred.
                .padding(start = 20.dp + GAP, end = 20.dp),
            horizontalArrangement = Arrangement.Center,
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
            FtwText(text = otp.code, style = style.copy(fontWeight = FontWeight.Bold), color = ink, maxLines = 1)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .clickable(onClickLabel = "Copy code", role = Role.Button) { OtpOnHome.copy(context, otp) }
                    .padding(horizontal = GAP),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(text = "Copy", style = style, color = ink, maxLines = 1)
            }
        }
    }
}

/**
 * The Settings switch. Codes come from SMS, so turning it on without SMS
 * access asks for it first, and the setting turns on only once access is
 * there when the user comes back.
 */
@Composable
fun ShowCodesRow(prefs: Prefs, onEnable: EnableCapability) {
    val context = LocalContext.current
    fun smsOn() = PermissionStatus.isSmsGranted(context)
    var on by remember { mutableStateOf(prefs.glanceShowCodes && smsOn()) }
    var asked by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (asked && smsOn()) {
            prefs.glanceShowCodes = true
            on = true
        }
        asked = false
    }
    SwitchRow("Show codes on home", on) { turnOn ->
        if (turnOn && !smsOn()) {
            asked = true
            onEnable(PermissionStatus.Capability.SMS, "To show sign-in codes on home, ftw reads them from your texts.")
        } else {
            prefs.glanceShowCodes = turnOn
            on = turnOn
            if (!turnOn) OtpOnHome.clear(context)
        }
    }
}
