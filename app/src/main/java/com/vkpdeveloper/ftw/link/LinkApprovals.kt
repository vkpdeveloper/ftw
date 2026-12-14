package com.vkpdeveloper.ftw.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.core.app.NotificationManagerCompat
import com.vkpdeveloper.ftw.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * A computer asking for the owner's fingerprint: "Run as admin on MacBook?"
 * with the full command, or "Unlock MacBook?". Each one is a heads-up
 * notification whose tap (or Approve) opens [LinkApproveActivity], which
 * shows the fingerprint prompt bound to [ApproveKeys.APPROVE]; only a
 * fingerprint makes the signature. Deny, swiping it away, or time running
 * out is a no. Nothing here ever says yes on its own, and there is no
 * "remember" choice.
 */
internal object LinkApprovals {
    private const val TAG = "LinkApprovals"
    private const val CHANNEL = "computer_approvals"
    private const val NOTICE_TAG = "approve"
    const val EXTRA_ID = "approval"
    const val DENY = "com.vkpdeveloper.ftw.approve.DENY"

    class Pending(
        val id: Int,
        val title: String,
        val text: String,
        val payload: ByteArray,
        /** The biometric-bound key that signs: [ApproveKeys.APPROVE] or [ApproveKeys.SSH]. */
        val alias: String = ApproveKeys.APPROVE,
        val result: CompletableDeferred<ByteArray?> = CompletableDeferred(),
    )

    private val pending = ConcurrentHashMap<Int, Pending>()
    private val ids = AtomicInteger(1)

    /** Whether this phone can approve at all: a strong biometric is enrolled. */
    fun available(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Asks the owner, and returns the [ApproveKeys.APPROVE] signature over
     * [payload], or null when they said no or did not answer in [timeoutMs].
     */
    suspend fun sign(
        context: Context,
        title: String,
        text: String,
        payload: ByteArray,
        timeoutMs: Long,
        alias: String = ApproveKeys.APPROVE,
    ): ByteArray? {
        if (!available(context)) throw LinkError.unsupported("Set up a fingerprint on the phone first")
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) throw LinkError.denied("Allow CalmOS notifications on the phone first")
        // Makes the key now, so a first approval is not slowed by it in front of the prompt,
        // and finds a key that new fingerprints voided before anyone is asked.
        ApproveKeys.approveSigner(context, alias)
        val ask = Pending(ids.getAndIncrement(), title, text, payload, alias)
        pending[ask.id] = ask
        try {
            show(context, ask, timeoutMs)
            // Straight to the prompt where Android lets a background app open a screen; the notification otherwise.
            runCatching { context.startActivity(activityIntent(context, ask.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Log.i(TAG, "Prompt waits for a tap on the notification") }
            return withTimeoutOrNull(timeoutMs) { ask.result.await() }
        } finally {
            pending.remove(ask.id)
            ask.result.complete(null)
            cancel(context, ask.id)
        }
    }

    fun take(id: Int): Pending? = pending[id]

    fun answer(id: Int, signature: ByteArray?) {
        pending[id]?.result?.complete(signature)
    }

    private fun activityIntent(context: Context, id: Int): Intent =
        Intent(context, LinkApproveActivity::class.java)
            .putExtra(EXTRA_ID, id)
            .setData(Uri.Builder().scheme("calmos-approve").authority("a").appendPath(id.toString()).build())

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Approvals for your computers", NotificationManager.IMPORTANCE_HIGH).apply { setShowBadge(false) },
        )
    }

    @Suppress("DEPRECATION")
    private fun builder(context: Context): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL)
        } else {
            Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        }

    private fun show(context: Context, ask: Pending, timeoutMs: Long) {
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, ask.id, activityIntent(context, ask.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val deny = PendingIntent.getBroadcast(
            context, ask.id,
            Intent(context, ApproveReceiver::class.java).setAction(DENY).putExtra(EXTRA_ID, ask.id)
                .setData(Uri.Builder().scheme("calmos-approve").authority("d").appendPath(ask.id.toString()).build()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(context, R.drawable.ic_computer_tile)
        val builder = builder(context)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(ask.title)
            .setContentText(ask.text)
            .setStyle(Notification.BigTextStyle().bigText(ask.text))
            .setShowWhen(true)
            // Kept up while the prompt runs; it goes when the answer comes or time runs out.
            .setAutoCancel(false)
            .setContentIntent(open)
            .setDeleteIntent(deny)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                builder(context)
                    .setSmallIcon(R.drawable.ic_computer_tile)
                    .setContentTitle("A computer is asking for your fingerprint")
                    .setContentText("Unlock the phone to see what.")
                    .build(),
            )
            .addAction(Notification.Action.Builder(icon, "Approve", open).build())
            .addAction(Notification.Action.Builder(icon, "Deny", deny).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(timeoutMs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setAllowSystemGeneratedContextualActions(false)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(NOTICE_TAG, ask.id, builder.build()) }
    }

    private fun cancel(context: Context, id: Int) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTICE_TAG, id) }
    }

    /** A one-off note on the phone, such as an unlock that did not work. */
    fun notice(context: Context, title: String, text: String) {
        ensureChannel(context)
        val builder = builder(context)
            .setSmallIcon(R.drawable.ic_computer_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(NOTICE_TAG, 0, builder.build()) }
    }
}

/** Deny, and a swiped-away approval. */
class ApproveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != LinkApprovals.DENY) return
        val id = intent.getIntExtra(LinkApprovals.EXTRA_ID, -1)
        if (id > 0) LinkApprovals.answer(id, null)
    }
}
