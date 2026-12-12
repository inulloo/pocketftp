package net.inull.pocketftp

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkRepositoryTest {

    private val wifi = NetworkOption("wlan0", "192.168.1.10")
    private val cell = NetworkOption("ccmni0", "10.1.2.3")
    private val cell2 = NetworkOption("ccmni1", "10.1.2.4")

    @Test
    fun `wifi is ordered first`() {
        val ordered = normalizeNetworks(listOf(cell, wifi, cell2))
        assertEquals(listOf(wifi, cell, cell2), ordered)
    }

    @Test
    fun `duplicates are removed`() {
        val ordered = normalizeNetworks(listOf(wifi, wifi, cell, cell))
        assertEquals(listOf(wifi, cell), ordered)
    }

    @Test
    fun `same interface with different ips keeps both`() {
        val other = NetworkOption("ccmni0", "10.1.2.99")
        val ordered = normalizeNetworks(listOf(cell, other))
        assertEquals(2, ordered.size)
    }

    @Test
    fun `saved address is honored`() {
        val ordered = normalizeNetworks(listOf(wifi, cell))
        assertEquals(1, indexOfSaved(ordered, cell.ip))
    }

    @Test
    fun `unknown saved address falls back to first`() {
        val ordered = normalizeNetworks(listOf(wifi, cell))
        assertEquals(0, indexOfSaved(ordered, "172.16.0.9"))
        assertEquals(0, indexOfSaved(emptyList(), ""))
    }

    @Test
    fun `isWifi only matches wlan prefix`() {
        assertEquals(true, wifi.isWifi)
        assertEquals(false, NetworkOption("eth0", "10.0.0.1").isWifi)
    }
}
