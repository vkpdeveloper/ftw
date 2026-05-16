package com.vkpdeveloper.ftw.helper

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.core.content.getSystemService
import java.net.NetworkInterface

/**
 * Helpers for inspecting and toggling the Tailscale VPN.
 *
 * State detection is best-effort — Android does not expose which app owns an
 * active VPN. We combine two signals:
 *   1. Any active network has [NetworkCapabilities.TRANSPORT_VPN].
 *   2. There is a network interface whose name starts with `tailscale` (the
 *      tunnel device used by the Tailscale Android client).
 *
 * Either signal alone is treated as "Tailscale active" because the interface
 * check is tighter (Tailscale-specific) and the transport check covers the
 * common single-VPN setup.
 */
object TailscaleHelper {

    private const val PACKAGE = "com.tailscale.ipn"
    private const val RECEIVER = "com.tailscale.ipn.IPNReceiver"
    private const val ACTION_CONNECT = "com.tailscale.ipn.CONNECT_VPN"
    private const val ACTION_DISCONNECT = "com.tailscale.ipn.DISCONNECT_VPN"
    private const val INTERFACE_PREFIX = "tailscale"

    fun isInstalled(context: Context): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    PACKAGE,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun isActive(context: Context): Boolean {
        return hasTailscaleInterface() || hasActiveVpnTransport(context)
    }

    fun connect(context: Context) {
        if (!isInstalled(context)) {
            openPlayStore(context)
            return
        }
        sendCommand(context, ACTION_CONNECT)
    }

    fun disconnect(context: Context) {
        if (!isInstalled(context)) return
        sendCommand(context, ACTION_DISCONNECT)
    }

    private fun sendCommand(context: Context, action: String) {
        val intent = Intent(action).apply {
            component = ComponentName(PACKAGE, RECEIVER)
        }
        runCatching { context.sendBroadcast(intent) }
    }

    private fun hasActiveVpnTransport(context: Context): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        // On API 23+, ask each active network whether it carries VPN traffic.
        return runCatching {
            cm.allNetworks.any { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
        }.getOrDefault(false)
    }

    private fun hasTailscaleInterface(): Boolean {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            interfaces.toList().any { iface ->
                iface.isUp &&
                    iface.name?.lowercase()?.startsWith(INTERFACE_PREFIX) == true
            }
        }.getOrDefault(false)
    }

    private fun openPlayStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE"),
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        runCatching { context.startActivity(market) }
            .onFailure { runCatching { context.startActivity(web) } }
    }
}
