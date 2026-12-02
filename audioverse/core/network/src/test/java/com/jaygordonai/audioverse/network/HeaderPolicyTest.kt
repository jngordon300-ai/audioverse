package com.jaygordonai.audioverse.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Council ruling U26: plain-http token sends need a VPN that carries the host (or the trusted-Wi-Fi opt-in). */
class HeaderPolicyTest {
    private val cfg = AuthConfig(
        jellyfinHost = "media.example.com", jellyfinToken = "tok", tunnelHost = "media.example.com",
        cfClientId = "id", cfClientSecret = "sec", privateHost = "100.101.102.103"
    )

    @Test fun privateHttpWithoutVpnGetsNothingEvenIfTheServerIdIsReplayed() {
        // A device at the same private IP that echoes the real server ID is irrelevant here:
        // without the transport policy the request carries no credentials at all.
        assertTrue(SecureHeaderInterceptor.headersFor(cfg, https = false, host = "100.101.102.103", plainHttpAllowed = false).isEmpty())
    }

    @Test fun privateHttpWithVpnGetsTokenButNeverAccessKeys() {
        val h = SecureHeaderInterceptor.headersFor(cfg, https = false, host = "100.101.102.103", plainHttpAllowed = true)
        assertEquals(setOf("Authorization", "X-Emby-Token"), h.keys)
    }

    @Test fun otherHostsAndPublicHttpNeverGetCredentials() {
        assertTrue(SecureHeaderInterceptor.headersFor(cfg, false, "media.example.com", true).isEmpty())
        assertTrue(SecureHeaderInterceptor.headersFor(cfg, true, "cdn.other.com", true).isEmpty())
        assertTrue(SecureHeaderInterceptor.headersFor(cfg, false, "100.101.102.104", true).isEmpty())
    }

    @Test fun httpsTunnelGetsAccessKeysAndToken() {
        val h = SecureHeaderInterceptor.headersFor(cfg, true, "media.example.com", false)
        assertEquals(setOf("CF-Access-Client-Id", "CF-Access-Client-Secret", "Authorization", "X-Emby-Token"), h.keys)
    }

    @Test fun policyNeedsAVpnThatCarriesTheHostOrTrustedWifi() {
        val tailscale = listOf(VpnRoute("100.64.0.0/10"))
        try {
            PrivateTransportPolicy.setVpn(false); PrivateTransportPolicy.onWifi = true; PrivateTransportPolicy.trustHomeWifi = false
            assertEquals(false, PrivateTransportPolicy.plainHttpAllowed("100.101.102.103"))
            PrivateTransportPolicy.trustHomeWifi = true
            assertEquals(true, PrivateTransportPolicy.plainHttpAllowed("100.101.102.103"))
            PrivateTransportPolicy.onWifi = false
            assertEquals(false, PrivateTransportPolicy.plainHttpAllowed("100.101.102.103"))
            PrivateTransportPolicy.setVpn(true, tailscale)
            assertEquals(true, PrivateTransportPolicy.plainHttpAllowed("100.101.102.103"))
        } finally {
            PrivateTransportPolicy.setVpn(false); PrivateTransportPolicy.onWifi = false; PrivateTransportPolicy.trustHomeWifi = false
        }
    }

    @Test fun anyVpnIsNoLongerEnough() {
        // The reported gap: a commercial VPN (full tunnel, LAN bypassed) on public Wi-Fi with the
        // saved address at 192.168.x. Before the fix this sent the token over plain http.
        try {
            PrivateTransportPolicy.setVpn(true, listOf(VpnRoute("0.0.0.0/0"), VpnRoute("::/0")))
            assertEquals(false, PrivateTransportPolicy.plainHttpAllowed("192.168.1.50"))
            assertEquals(false, PrivateTransportPolicy.plainHttpAllowed("100.101.102.103"))
            val lan = AuthConfig(jellyfinHost = "media.example.com", jellyfinToken = "tok", privateHost = "192.168.1.50")
            assertTrue(SecureHeaderInterceptor.headersFor(lan, false, "192.168.1.50",
                PrivateTransportPolicy.plainHttpAllowed("192.168.1.50")).isEmpty())
        } finally {
            PrivateTransportPolicy.setVpn(false)
        }
    }

    @Test fun vpnOffClearsRoutes() {
        PrivateTransportPolicy.setVpn(false, listOf(VpnRoute("100.64.0.0/10")))
        assertEquals(false, PrivateTransportPolicy.vpnCarries("100.101.102.103"))
        assertEquals(false, PrivateTransportPolicy.vpnActive)
    }
}
