package com.auramusic.tv.core.webserver

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    /**
     * Resolves the TV's primary LAN IPv4 address (e.g. 192.168.1.42) for QR pairing.
     */
    fun getLocalIpAddress(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()

            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            ni.name.startsWith("eth") -> 0
                            ni.name.startsWith("wlan") -> 1
                            ip.startsWith("192.168.") -> 2
                            ip.startsWith("10.") -> 3
                            else -> 4
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
