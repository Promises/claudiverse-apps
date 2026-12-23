package dev.claudiverse.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbTunnelTest {

    @Test
    fun subnetsAreReadHoweverTheyAreSeparated() {
        val s = parseSubnets(" 198.51.100.0/24, 203.0.113.0/24\n192.0.2.7/24 198.51.100.9/24 ")
        assertEquals(listOf("198.51.100.0/24", "203.0.113.0/24", "192.0.2.0/24"), s.good)
        assertTrue(s.usable)
    }

    @Test
    fun aDefaultRouteOrNonsenseIsRefused() {
        val s = parseSubnets("0.0.0.0/0 128.0.0.0/1 192.0.2.0 192.0.2.300/24 192.0.2.0/33 home/24 192.0.2.0/24")
        assertEquals(listOf("0.0.0.0/0", "128.0.0.0/1", "192.0.2.0", "192.0.2.300/24", "192.0.2.0/33", "home/24"), s.bad)
        assertFalse("one bad entry stops the save", s.usable)
        assertFalse("nothing to route", parseSubnets("  ").usable)
    }

    @Test
    fun theServerStaysReachable() {
        val nets = listOf("198.51.100.0/24")
        assertEquals("inside: nothing added", nets, tunnelRoutes(nets, "http://198.51.100.95:4010"))
        assertEquals(nets + "203.0.113.5/32", tunnelRoutes(nets, "http://203.0.113.5:4010"))
        assertEquals("a name is not looked up", nets, tunnelRoutes(nets, "https://server.example"))
    }

    @Test
    fun adbModeNeverHasADefaultRouteNorTakesRoutesFromTheServer() {
        val r = ProfileRouting.only(listOf("198.51.100.0/24", "203.0.113.0/24"))
        assertFalse(r.defaultV4)
        assertFalse(r.defaultV6)
        assertTrue(r.noPull)
        assertEquals("198.51.100.0/24 203.0.113.0/24", r.routesV4)
        assertFalse("IPv6 on the Wi-Fi stays usable", r.blockUnusedFamilies)
    }
}
