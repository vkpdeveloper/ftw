package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupCard
import com.vkpdeveloper.ftw.ui.compose.screens.settings.bigNumberStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwStyleController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * A computer on the account asks to pair over the relay, and this phone
 * confirms (docs/companion-protocol-relay.md, "Pairing over the relay"):
 * "Pair with <computer>?" with the code, over whatever is on screen. Opened
 * straight away where Android lets a background app open a screen; the
 * heads-up notification opens it otherwise. Both go once the offer is
 * settled, however it ends.
 */
internal object LinkPairPrompt {
    private const val TAG = "LinkPairPrompt"
    private const val NOTICE_TAG = "pair"
    private const val SHOW_MS = 2 * 60_000L
    /** One notification id per offer, so an ended offer's cleanup never takes down the next one's. */
    private val noticeIds = AtomicInteger()

    fun show(context: Context, offer: LinkPairingOffer) {
        val id = noticeIds.incrementAndGet()
        notify(context, offer, id)
        runCatching { context.startActivity(intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.i(TAG, "Prompt waits for a tap on the notification") }
        Link.scope.launch {
            Link.state.first { it.offer != offer }
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, id) }
        }
    }

    private fun intent(context: Context): Intent = Intent(context, LinkPairActivity::class.java)

    private fun notify(context: Context, offer: LinkPairingOffer, id: Int) {
        LinkApprovals.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0, intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = LinkApprovals.builder(context)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle("Pair with ${offer.name}?")
            .setContentText("Code ${spaced(offer.code)}")
            .setShowWhen(true)
            // Kept after a tap: leaving the prompt keeps the offer, and the notification brings it back.
            .setAutoCancel(false)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                LinkApprovals.builder(context)
                    .setSmallIcon(R.drawable.ic_computer_tile)
                    .setContentTitle("A computer asks to pair")
                    .build(),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(SHOW_MS)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(NOTICE_TAG, id, builder.build()) }
    }

    /** "123 456". */
    fun spaced(code: String): String = code.chunked(3).joinToString(" ")
}

/**
 * The relay pairing prompt ([LinkPairPrompt]). It shows on the lock screen
 * too, so the code is there at once, but Pair on a locked phone asks to
 * unlock first. Deny turns the computer down; leaving the prompt does not,
 * and the notification brings it back until the window runs out.
 */
class LinkPairActivity : ComponentActivity() {
    override fun attachBaseContext(context: Context) {
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale *= Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Unlocking from here needs requestDismissKeyguard (Android 8); before it the prompt waits for the unlock.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        FtwStyleController.init(prefs)
        setContent {
            FtwTheme(darkTheme = true) { Prompt() }
        }
    }

    @Composable
    private fun Prompt() {
        val state by Link.state.collectAsState()
        val offer = state.offer?.takeIf { it.relay && !it.confirmOnComputer }
        if (offer == null) {
            LaunchedEffect(Unit) { finish() }
            return
        }
        LinkPairCard(
            offer = offer,
            onDeny = {
                Link.endRelayPairing()
                finish()
            },
            onPair = { pair(offer) },
            onLeave = ::finish,
        )
    }

    private fun pair(offer: LinkPairingOffer) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        Link.acceptPairing(offer)
                        finish()
                    }
                },
            )
            return
        }
        Link.acceptPairing(offer)
        finish()
    }
}

/** "Pair with <computer>?", the code, Deny and Pair. */
@Composable
internal fun LinkPairCard(offer: LinkPairingOffer, onDeny: () -> Unit, onPair: () -> Unit, onLeave: () -> Unit) {
    PopupCard(onDismiss = onLeave) {
        FtwText(
            text = "Pair with ${offer.name}?",
            style = FtwTheme.typography.textSmallBold,
            color = FtwTheme.colors.primary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        FtwText(
            text = LinkPairPrompt.spaced(offer.code),
            style = bigNumberStyle().copy(fontSize = 40.sp, letterSpacing = 2.sp),
            color = FtwTheme.colors.primary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        )
        PopupButtons(ghost = "Deny", solid = "Pair", onGhost = onDeny, onSolid = onPair)
    }
}
