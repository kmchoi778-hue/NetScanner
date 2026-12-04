package com.plcstudy.netscan

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

/** 폰이 지금 연결된 네트워크 정보 */
data class NetInfo(
    val kind: String,              // Wi-Fi / 이더넷 / 핫스팟·기타 / 연결 없음
    val network: Network?,         // 스캔할 때 이 네트워크로 고정
    val iface: String?,
    val ip: String?,
    val prefix: Int,
    val gateway: String?,
    val dns: List<String>,
    val ssid: String?,
    val linkSpeedMbps: Int?,
    val rssi: Int?,
    val freqMHz: Int?,
    val hasInternet: Boolean,
    val mobileAlsoOn: Boolean
) {
    val mask: String get() = IpUtil.toIp(IpUtil.prefixMask(prefix))

    /** 기본 스캔 범위: /24 이하는 전체, 더 넓은 망은 내 IP 기준 /24 */
    fun defaultRange(): Pair<String, String>? {
        val me = ip?.let { IpUtil.toLong(it) } ?: return null
        val p = if (prefix in 24..30) prefix else 24
        val m = IpUtil.prefixMask(p)
        val net = me and m
        val bc = net or (m.inv() and 0xFFFFFFFFL)
        return IpUtil.toIp(net + 1) to IpUtil.toIp(bc - 1)
    }
}

object IpUtil {
    fun toLong(ip: String): Long? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        var v = 0L
        for (x in p) {
            val n = x.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun toIp(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

    fun prefixMask(p: Int): Long = if (p <= 0) 0L else ((0xFFFFFFFFL shl (32 - p)) and 0xFFFFFFFFL)
}

object NetInfoReader {

    @Suppress("DEPRECATION")
    fun read(ctx: Context): NetInfo {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork

        // Wi-Fi·이더넷 중 IPv4 주소가 있는 네트워크 찾기 (인터넷 없는 공장 Wi-Fi 도 포함)
        var chosen: Network? = null
        var chosenCaps: NetworkCapabilities? = null
        var chosenLp: LinkProperties? = null
        var mobileOn = false
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            val lp = cm.getLinkProperties(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) { mobileOn = true; continue }
            val lan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!lan) continue
            if (lp.linkAddresses.none { it.address is Inet4Address }) continue
            if (chosen == null || n == active) {
                chosen = n; chosenCaps = caps; chosenLp = lp
            }
        }

        if (chosen != null && chosenLp != null && chosenCaps != null) {
            val la = chosenLp.linkAddresses.first { it.address is Inet4Address }
            val gw = chosenLp.routes.firstOrNull { r ->
                r.gateway is Inet4Address && r.destination.prefixLength == 0
            }?.gateway?.hostAddress
            val dns = chosenLp.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
            val isWifi = chosenCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            var ssid: String? = null
            var speed: Int? = null
            var rssi: Int? = null
            var freq: Int? = null
            if (isWifi) {
                try {
                    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    val wi = wm.connectionInfo
                    if (wi != null) {
                        val s = wi.ssid?.trim('"')
                        ssid = if (s.isNullOrEmpty() || s == "<unknown ssid>") null else s
                        speed = wi.linkSpeed.takeIf { it > 0 }
                        rssi = wi.rssi.takeIf { it > -127 && it < 0 }
                        freq = wi.frequency.takeIf { it > 0 }
                    }
                } catch (_: Exception) {}
            }
            return NetInfo(
                kind = if (isWifi) "Wi-Fi" else L.s(R.string.kind_ethernet),
                network = chosen,
                iface = chosenLp.interfaceName,
                ip = la.address.hostAddress,
                prefix = la.prefixLength,
                gateway = gw,
                dns = dns,
                ssid = ssid,
                linkSpeedMbps = speed,
                rssi = rssi,
                freqMHz = freq,
                hasInternet = chosenCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                mobileAlsoOn = mobileOn
            )
        }

        // 핫스팟(테더링) 등: 네트워크 인터페이스에서 직접 찾기
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name ?: ""
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address
                    if (a is Inet4Address && a.isSiteLocalAddress) {
                        return NetInfo(
                            kind = L.s(R.string.kind_hotspot), network = null, iface = name, ip = a.hostAddress,
                            prefix = ia.networkPrefixLength.toInt(), gateway = null, dns = emptyList(),
                            ssid = null, linkSpeedMbps = null, rssi = null, freqMHz = null,
                            hasInternet = false, mobileAlsoOn = mobileOn
                        )
                    }
                }
            }
        } catch (_: Exception) {}

        return NetInfo(L.s(R.string.kind_none), null, null, null, 24, null, emptyList(), null, null, null, null, false, mobileOn)
    }

    fun needsLocationForSsid(): Boolean = Build.VERSION.SDK_INT >= 27
}
