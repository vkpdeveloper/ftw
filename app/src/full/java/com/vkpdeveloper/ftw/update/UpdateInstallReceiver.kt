package com.vkpdeveloper.ftw.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat

/**
 * Android's installer reports here on the session [AppUpdater] committed.
 * Its confirmation screen comes back as [PackageInstaller.STATUS_PENDING_USER_ACTION]
 * and is shown right away: the person has just tapped Install.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    AppUpdater.installFailed()
                    return
                }
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure {
                        Log.w(TAG, "Couldn't show the installer: ${it.javaClass.simpleName}")
                        AppUpdater.installFailed()
                    }
            }
            // The new version replaces this process; nothing more to do here.
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdater.installCancelled()
            else -> {
                Log.w(TAG, "Install failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
                // What Android answers when it won't take the compile profile.
                AppUpdater.installRefused(context, retry = status == PackageInstaller.STATUS_FAILURE_INVALID)
            }
        }
    }

    companion object {
        private const val TAG = "UpdateInstall"

        /**
         * Explicit, to this receiver only. Mutable because the installer adds
         * the status extras to it.
         */
        fun pendingIntent(context: Context, sessionId: Int): PendingIntent {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName),
                flags,
            )
        }
    }
}
