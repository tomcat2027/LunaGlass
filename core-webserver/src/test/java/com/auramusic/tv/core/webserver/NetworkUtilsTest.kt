package com.auramusic.tv.core.webserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * JVM tests for [NetworkUtils]' LAN address selection. The pure selection helper is driven with
 * synthetic interface snapshots; getLocalIpAddress itself is only smoke-tested.
 */
class NetworkUtilsTest {

    private fun iface(
        name: String,
        vararg addresses: String,
        up: Boolean = true,
        loopback: Boolean = false,
        virtual: Boolean = false
    ) = NetworkInterfaceSnapshot(
        name = name,
        isUp = up,
        isLoopback = loopback,
        isVirtual = virtual,
        addresses = addresses.map { InetAddress.getByName(it) }
    )

    @Test
    fun `returns loopback when there are no usable interfaces`() {
        assertEquals("127.0.0.1", selectLocalIpv4Address(emptyList()))
        assertEquals("127.0.0.1", selectLocalIpv4Address(listOf(iface("eth0"))))
    }

    @Test
    fun `ethernet outranks wifi regardless of interface order`() {
        val result = selectLocalIpv4Address(
            listOf(
                iface("wlan0", "192.168.1.50"),
                iface("eth0", "10.0.0.20")
            )
        )
        assertEquals("10.0.0.20", result)

        val wifiOnly = selectLocalIpv4Address(
            listOf(
                iface("rmnet0", "192.168.9.9"),
                iface("wlan0", "10.1.2.3")
            )
        )
        assertEquals("10.1.2.3", wifiOnly)
    }

    @Test
    fun `private ranges are preferred over other addresses`() {
        assertEquals(
            "192.168.42.1",
            selectLocalIpv4Address(
                listOf(
                    iface("tun0", "8.8.8.8"),
                    iface("rmnet0", "10.0.0.2"),
                    iface("usb0", "192.168.42.1")
                )
            )
        )
        assertEquals(
            "10.0.0.2",
            selectLocalIpv4Address(
                listOf(
                    iface("tun0", "8.8.8.8"),
                    iface("rmnet0", "10.0.0.2")
                )
            )
        )
        assertEquals(
            "172.16.5.5",
            selectLocalIpv4Address(listOf(iface("tun0", "172.16.5.5")))
        )
    }

    @Test
    fun `down loopback and virtual interfaces are skipped`() {
        val result = selectLocalIpv4Address(
            listOf(
                iface("eth0", "10.0.0.1", up = false),
                iface("wlan0", "10.0.0.2", loopback = true),
                iface("docker0", "172.17.0.1", virtual = true),
                iface("wlan1", "192.168.1.9")
            )
        )
        assertEquals("192.168.1.9", result)
    }

    @Test
    fun `IPv6 loopback any-local multicast and link-local addresses are never advertised`() {
        assertEquals(
            "127.0.0.1",
            selectLocalIpv4Address(listOf(iface("eth0", "2001:db8::1", "fe80::1")))
        )
        assertEquals(
            "127.0.0.1",
            selectLocalIpv4Address(
                listOf(iface("eth0", "127.0.0.1", "0.0.0.0", "224.0.0.1", "169.254.10.20"))
            )
        )
        assertEquals(
            "192.168.1.2",
            selectLocalIpv4Address(
                listOf(iface("eth0", "127.0.0.1", "169.254.10.20", "192.168.1.2"))
            )
        )
        assertEquals(
            "10.1.1.1",
            selectLocalIpv4Address(
                listOf(
                    iface("rmnet0", "169.254.10.20", "10.1.1.1"),
                    iface("wlan0", "fe80::2")
                )
            )
        )
    }

    @Test
    fun `first address wins when two addresses share the same priority`() {
        assertEquals(
            "10.0.0.5",
            selectLocalIpv4Address(listOf(iface("eth0", "10.0.0.5", "192.168.1.5")))
        )
    }

    @Test
    fun `getLocalIpAddress returns a parseable IPv4 or loopback on this host`() {
        val ip = NetworkUtils.getLocalIpAddress()
        assertTrue(ip.isNotBlank())
        val parsed = InetAddress.getByName(ip)
        assertTrue("expected IPv4 but was $ip", parsed is java.net.Inet4Address)
    }
}
