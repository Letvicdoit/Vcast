package com.vcast.sender.net

import com.vcast.sender.net.Discovery.Companion.InterfaceAddress4
import com.vcast.sender.net.Discovery.Companion.InterfaceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class NetworkSelectionTest {
    private fun v4(s: String) = InetAddress.getByName(s) as Inet4Address
    private fun addr(ip: String, prefix: Int, bcast: String?) = InterfaceAddress4(v4(ip), prefix, bcast?.let { InetAddress.getByName(it) })
    private fun names(list: List<InetAddress>) = list.map { it.hostAddress }

    @Test
    fun limitedBroadcastAlwaysFirst() {
        assertEquals(listOf("255.255.255.255"), names(Discovery.broadcastTargets(emptyList())))
    }

    @Test
    fun everyUpInterfaceIsQueried() {
        val ifaces = listOf(
            InterfaceInfo("lo", up = true, loopback = true, addresses = listOf(addr("127.0.0.1", 8, null))),
            InterfaceInfo("wlan0", true, false, listOf(addr("192.168.1.23", 24, "192.168.1.255"))),
            // the phone's own hotspot, not a ConnectivityManager network
            InterfaceInfo("ap0", true, false, listOf(addr("192.168.43.1", 24, "192.168.43.255"))),
            // broadcast not reported: computed from the prefix
            InterfaceInfo("swlan0", true, false, listOf(addr("10.42.0.1", 16, null))),
            InterfaceInfo("rndis0", true, false, listOf(addr("192.168.42.129", 24, "192.168.42.255"))),
            // down, mobile data without broadcast, link-local only
            InterfaceInfo("wlan1", false, false, listOf(addr("192.168.50.1", 24, "192.168.50.255"))),
            InterfaceInfo("rmnet_data0", true, false, listOf(addr("10.111.22.33", 32, null))),
            InterfaceInfo("p2p0", true, false, listOf(addr("169.254.3.4", 16, "169.254.255.255"))),
            // same subnet twice: no duplicate
            InterfaceInfo("wlan2", true, false, listOf(addr("192.168.1.99", 24, "192.168.1.255"))),
        )
        assertEquals(
            listOf("255.255.255.255", "192.168.1.255", "192.168.43.255", "10.42.255.255", "192.168.42.255"),
            names(Discovery.broadcastTargets(ifaces)),
        )
    }

    @Test
    fun classifyNetworks() {
        assertEquals(LocalNetwork.Kind.WIFI, LocalNetwork.classify(true, true, false, false, true))
        assertEquals(LocalNetwork.Kind.WIFI_NO_INTERNET, LocalNetwork.classify(true, false, false, false, true))
        assertEquals(LocalNetwork.Kind.WIFI_NO_INTERNET, LocalNetwork.classify(true, false, false, false, false))
        assertEquals(LocalNetwork.Kind.HOTSPOT, LocalNetwork.classify(false, false, false, true, true))
        assertEquals(LocalNetwork.Kind.HOTSPOT, LocalNetwork.classify(false, false, false, true, false))
        assertEquals(LocalNetwork.Kind.ETHERNET, LocalNetwork.classify(false, false, true, false, false))
        assertEquals(LocalNetwork.Kind.MOBILE_ONLY, LocalNetwork.classify(false, false, false, false, true))
        assertEquals(LocalNetwork.Kind.NONE, LocalNetwork.classify(false, false, false, false, false))
    }

    @Test
    fun tetherInterfaces() {
        for (n in listOf("ap0", "swlan0", "softap0", "wlan1", "rndis0", "usb0", "ncm0", "bt-pan")) {
            assertTrue(n, LocalNetwork.isTetherInterface(n, "wlan0"))
        }
        assertFalse(LocalNetwork.isTetherInterface("wlan0", "wlan0"))
        assertFalse(LocalNetwork.isTetherInterface("rmnet_data0", "wlan0"))
        assertFalse(LocalNetwork.isTetherInterface("lo", null))
        assertTrue(LocalNetwork.isTetherInterface("wlan0", null)) // no Wi-Fi client: wlan0 with an address is the hotspot
    }
}
