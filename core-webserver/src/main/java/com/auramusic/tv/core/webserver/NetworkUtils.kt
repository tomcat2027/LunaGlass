package com.auramusic.tv.core.webserver

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    /**
     * Resolves the TV's primary LAN IPv4 address (e.g. 192.168.1.42) for QR pairing.
     */
    fun getLocalIpAddress(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            selectLocalIpv4Address(
                interfaces.map { ni ->
                    NetworkInterfaceSnapshot(
                        name = ni.name,
                        isUp = ni.isUp,
                        isLoopback = ni.isLoopback,
                        isVirtual = ni.isVirtual,
                        addresses = ni.inetAddresses.toList()
                    )
                }
            )
        }.getOrDefault("127.0.0.1")
    }
}

/** Snapshot of the parts of [NetworkInterface] that matter for address selection. */
internal data class NetworkInterfaceSnapshot(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isVirtual: Boolean,
    val addresses: List<InetAddress>
)

/**
 * Picks the best LAN IPv4 address: Ethernet > Wi-Fi > 192.168.x.x > 10.x.x.x > anything else.
 * Loopback, link-local (169.254.x.x), any-local and multicast addresses are never advertised to
 * a phone, since they cannot be reached from another device on the LAN.
 */
internal fun selectLocalIpv4Address(interfaces: List<NetworkInterfaceSnapshot>): String {
    val candidates = mutableListOf<Pair<Int, String>>()

    for (ni in interfaces) {
        if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
        for (addr in ni.addresses) {
            if (addr !is Inet4Address) continue
            if (addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isAnyLocalAddress || addr.isMulticastAddress
            ) {
                continue
            }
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
    return candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
}
