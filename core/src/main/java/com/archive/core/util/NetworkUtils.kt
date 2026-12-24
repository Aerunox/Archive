package com.archive.core.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 网络连接状态工具（FEATURE-002 离线收藏与阅读）。
 */
object NetworkUtils {

    /**
     * 当前是否有可用的互联网连接。
     *
     * 只看 `NET_CAPABILITY_INTERNET`，**不**枚举 transport：系统 VPN（WireGuard / Clash 等）
     * 作为 activeNetwork 时 capabilities 只有 `TRANSPORT_VPN`、不会透传底层 Wi-Fi/蜂窝的
     * transport，旧实现按 (WIFI || CELLULAR || ETHERNET) 白名单判断会把"开着 VPN 但明明在线"
     * 误判成离线（收藏失败被当成离线入队并返回假成功等）。
     */
    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * 当前是否连接 Wi-Fi（FEATURE 设置项扩展批次二：仅 Wi-Fi 下载）。
     * 以传输层 TRANSPORT_WIFI 判定，不含蜂窝/以太网。
     *
     * VPN 作为 activeNetwork 时其 capabilities 只有 `TRANSPORT_VPN`（不透传底层 Wi-Fi），
     * 因此 VPN 场景改用 [ConnectivityManager.allNetworks] 找仍在线、带 INTERNET 能力的
     * 底层 WIFI 网络：VPN over Wi-Fi 视为在 Wi-Fi 上（"仅 Wi-Fi 下载"不再永久挂起），
     * VPN over 蜂窝仍返回 false（不违背"仅 Wi-Fi"的语义）。无 VPN 时行为不变。
     */
    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return try {
            cm.allNetworks.any { candidate ->
                val candidateCaps = cm.getNetworkCapabilities(candidate) ?: return@any false
                candidateCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    candidateCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (_: Exception) {
            false
        }
    }
}
