package com.jaygordonai.audioverse.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The VPN only counts when it really routes the mesh address into its tunnel. */
class VpnMeshTest {
    private val tailscale = listOf(VpnRoute("100.64.0.0/10"), VpnRoute("fd7a:115c:a1e0::/48"))

    @Test fun tailscaleRouteCarriesItsOwnAddresses() {
        assertTrue(VpnMesh.carries("100.101.102.103", tailscale))
        assertTrue(VpnMesh.carries("fd7a:115c:a1e0::1", tailscale))
        assertTrue(VpnMesh.carries("[fd7a:115c:a1e0:ab12::5]", tailscale))
    }

    @Test fun perPeerRoutesCount() {
        assertTrue(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("100.101.102.103/32"))))
        assertFalse(VpnMesh.carries("100.101.102.104", listOf(VpnRoute("100.101.102.103/32"))))
    }

    @Test fun catchAllRoutesNeverCount() {
        // Full-tunnel commercial VPNs: the 100.x traffic would go to the provider, not the Mac Mini.
        assertFalse(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("0.0.0.0/0"))))
        assertFalse(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("0.0.0.0/1"), VpnRoute("128.0.0.0/1"))))
        assertFalse(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("64.0.0.0/2"))))
        assertFalse(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("100.0.0.0/8"))))
        assertFalse(VpnMesh.carries("fd7a:115c:a1e0::1", listOf(VpnRoute("::/0"))))
        assertFalse(VpnMesh.carries("fd7a:115c:a1e0::1", listOf(VpnRoute("fd00::/8"))))
    }

    @Test fun homeLanAddressesNeverQualifyThroughAVpn() {
        // Even if the VPN claims the LAN (subnet router or a commercial VPN pushing it),
        // 192.168 / 10 / 172.16 need the Trusted home Wi-Fi opt-in instead.
        assertFalse(VpnMesh.carries("192.168.1.50", listOf(VpnRoute("192.168.1.0/24"))))
        assertFalse(VpnMesh.carries("10.0.0.5", listOf(VpnRoute("10.0.0.0/8"))))
        assertFalse(VpnMesh.carries("172.16.1.2", listOf(VpnRoute("172.16.0.0/12"))))
        assertFalse(VpnMesh.carries("192.168.1.50", listOf(VpnRoute("0.0.0.0/0"))))
    }

    @Test fun excludedRouteThatCarvesTheHostOutWins() {
        val routes = tailscale + VpnRoute("100.101.0.0/16", excluded = true)
        assertFalse(VpnMesh.carries("100.101.102.103", routes))
        assertTrue(VpnMesh.carries("100.64.0.9", routes))
        // A broader exclusion loses to the more specific tunnel route.
        assertTrue(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("100.0.0.0/8", excluded = true), VpnRoute("100.64.0.0/10"))))
    }

    @Test fun noRoutesFailsClosed() {
        assertFalse(VpnMesh.carries("100.101.102.103", emptyList()))
    }

    @Test fun hostnamesAndJunkNeverParse() {
        listOf("mac-mini.local", "media.jaygordonai.com", "cafe", "100.101.102", "100.101.102.256",
            "100.064.0.1", "fd7a::115c::1", "fd7a:115c:a1e0:zzzz::1", "", "1:2:3:4:5:6:7:8:9")
            .forEach { assertFalse(it, VpnMesh.carries(it, tailscale + VpnRoute("0.0.0.0/0") + VpnRoute("::/0"))) }
        // Malformed routes are ignored rather than trusted.
        assertFalse(VpnMesh.carries("100.101.102.103", listOf(VpnRoute("100.64.0.0/33"), VpnRoute("garbage"), VpnRoute("100.64.0.0"))))
    }

    @Test fun ipv6ParsingHandlesCompressionZonesAndEmbeddedV4() {
        assertTrue(VpnMesh.carries("fd7a:115c:a1e0:0:0:0:0:1", tailscale))
        assertTrue(VpnMesh.carries("fd7a:115c:a1e0::1%tun0", tailscale))
        assertTrue(VpnMesh.carries("fd7a:115c:a1e0::100.64.0.1", tailscale))
    }
}
