package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ipv6SupportTest {

    @Test
    fun `global unicast and ula ipv6 addresses are bindable`() {
        assertTrue(isBindableIpv6("240e:54d:10e:f6fc::1"))
        assertTrue(isBindableIpv6("2409:816d:14f:3a30:18f6:ae4b:20cf:6754"))
        assertTrue(isBindableIpv6("240e::1%wlan0"))
        assertTrue(isBindableIpv6("fc00::1"))
        assertTrue(isBindableIpv6("fd12:3456::abcd"))
        assertTrue(isBindableIpv6("2001:db8:0:0:0:0:2:1"))
    }

    @Test
    fun `link local loopback multicast and v4 mapped addresses are not bindable`() {
        assertFalse(isBindableIpv6("fe80::1"))
        assertFalse(isBindableIpv6("fe80::346f:f7ff:fe8d:d9e1%wlan0"))
        assertFalse(isBindableIpv6("::1"))
        assertFalse(isBindableIpv6("::"))
        assertFalse(isBindableIpv6("ff02::1"))
        assertFalse(isBindableIpv6("fec0::1"))
        assertFalse(isBindableIpv6("::ffff:192.168.1.10"))
        assertFalse(isBindableIpv6("::ffff:c0a8:10a"))
        assertFalse(isBindableIpv6("192.168.1.10"))
        assertFalse(isBindableIpv6("not-an-address"))
    }

    @Test
    fun `option knows its family`() {
        assertTrue(NetworkOption("ccmni1", "240e:54d:10e:f6fc::1").isIpv6)
        assertFalse(NetworkOption("wlan0", "192.168.89.208").isIpv6)
        assertFalse(NetworkOption("wlan0", "").isIpv6)
    }

    @Test
    fun `ipv4 options stay first and ipv6 come after wifi-first grouping`() {
        val wifi4 = NetworkOption("wlan0", "192.168.89.208")
        val cell1v6 = NetworkOption("ccmni1", "240e:54d:10e:f6fc::1")
        val cell2v6 = NetworkOption("ccmni2", "2409:816d:14f:3a30:18f6:ae4b:20cf:6754")
        val cell4 = NetworkOption("ccmni0", "10.1.2.3")
        val ordered = normalizeNetworks(listOf(cell2v6, cell4, wifi4, cell1v6))
        assertEquals(listOf(wifi4, cell4, cell1v6, cell2v6), ordered)
    }

    @Test
    fun `saved ipv6 address is honored and unknown or legacy wildcard saved value falls back to wifi`() {
        val wifi4 = NetworkOption("wlan0", "192.168.89.208")
        val cell1v6 = NetworkOption("ccmni1", "240e:54d:10e:f6fc::1")
        val options = normalizeNetworks(listOf(wifi4, cell1v6))
        assertEquals(listOf(wifi4, cell1v6), options)
        assertEquals(1, indexOfSaved(options, "240e:54d:10e:f6fc::1"))
        assertEquals(0, indexOfSaved(options, ""))
        assertEquals(0, indexOfSaved(options, "2001:db8::9"))
        // 旧版本保存过的通配哨兵 "*" 已不再对应任何选项，自动回退到第一项（Wi‑Fi）
        assertEquals(0, indexOfSaved(options, "*"))
    }

    @Test
    fun `site host accepts bare and bracketed ipv6 literals`() {
        assertEquals("240e:54d:10e:f6fc::1", SiteValidator.normalizeHost("240e:54d:10e:f6fc::1"))
        assertEquals("240e:54d:10e:f6fc::1", SiteValidator.normalizeHost("  [240e:54d:10e:f6fc::1]  "))
        assertEquals("240e:54d:10e:f6fc::1", SiteValidator.normalizeHost("[240e:54d:10e:f6fc::1]:2121"))
        assertEquals("240e:54d:10e:f6fc::1", SiteValidator.normalizeHost("ftp://[240e:54d:10e:f6fc::1]:2121/"))
        assertEquals(null, SiteValidator.errorOf("v6", "240e:54d:10e:f6fc::1", "2121"))
    }
}
