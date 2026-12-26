package com.munmusic.app.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalAddressTest {
    @Test fun picksWifiOrTheHotspot() {
        assertEquals("192.168.1.5", pickAddress(listOf("rmnet0" to "10.2.3.4", "tun0" to "10.8.0.2", "wlan0" to "192.168.1.5")))
        assertEquals("192.168.43.1", pickAddress(listOf("ap0" to "192.168.43.1"))) // điện thoại phát hotspot
        assertNull(pickAddress(listOf("rmnet0" to "10.2.3.4")))
        assertNull(pickAddress(emptyList()))
    }

    @Test fun wifiWinsOverTheHotspotWhateverTheOrder() {
        assertEquals("192.168.1.5", pickAddress(listOf("ap_br_wlan2" to "10.1.1.1", "wlan2" to "10.1.1.2", "wlan0" to "192.168.1.5")))
        assertEquals("192.168.1.5", pickAddress(listOf("swlan0" to "192.168.43.1", "wlan0" to "192.168.1.5")))
    }

    @Test fun knowsTheHotspotNamesOfDifferentPhones() {
        for (name in listOf("ap0", "swlan0", "softap0", "ap_br_wlan2", "wlan1")) {
            assertEquals(name, "192.168.43.1", pickAddress(listOf(name to "192.168.43.1")))
        }
    }

    @Test fun neverUsesOtherNetworks() {
        for (name in listOf("rmnet_data0", "ccmni0", "v4-rmnet0", "tun0", "ppp0", "wg0", "ipsec1", "rndis0", "eth0", "p2p-wlan0-0", "lo", "dummy0", "apcli")) {
            assertNull(name, pickAddress(listOf(name to "192.168.43.1")))
        }
    }

    @Test fun anAddressWithoutARealNetworkIsNoUse() {
        assertNull(pickAddress(listOf("wlan0" to "169.254.10.1")))
    }

    // Ghép tin từ ConnectivityManager với danh sách cổng mạng của máy

    private val home = "wlan0" to "192.168.1.5"
    private val hotspot = "ap0" to "192.168.43.1"

    @Test fun aLostWifiIsGoneEvenIfItsPortStillShowsTheAddress() {
        val addresses = KnownAddresses { listOf(home) }
        addresses.wifiChanged("net", listOf(home))
        assertEquals(listOf(home), addresses.all())
        addresses.wifiLost("net")
        assertEquals(emptyList<Any>(), addresses.all())
        addresses.wifiChanged("net 2", listOf(home))
        assertEquals(listOf(home), addresses.all())
    }

    @Test fun aChangedAddressReplacesTheOldOne() {
        val addresses = KnownAddresses { listOf(home) }
        addresses.wifiChanged("net", listOf(home))
        val moved = "wlan0" to "192.168.1.77"
        addresses.wifiChanged("net", listOf(moved))
        assertEquals(listOf(moved), addresses.all())
    }

    @Test fun theHotspotIsReadFromTheInterfaces() {
        var interfaces = listOf(hotspot)
        val addresses = KnownAddresses { interfaces }
        addresses.wifiLost("never seen")
        assertEquals(listOf(hotspot), addresses.all())
        interfaces = emptyList()
        assertEquals(emptyList<Any>(), addresses.all())
    }

    @Test fun aHotspotMayReuseThePortAndAddressOfALostWifi() {
        val addresses = KnownAddresses { listOf(home) }
        addresses.wifiChanged("net", listOf(home))
        addresses.wifiLost("net")
        addresses.hotspotChanged()
        assertEquals(listOf(home), addresses.all())
    }
}
