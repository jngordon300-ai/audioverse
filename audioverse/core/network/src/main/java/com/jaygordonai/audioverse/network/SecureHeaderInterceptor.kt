package com.jaygordonai.audioverse.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * When the home-server token may travel over plain http to the saved private IP.
 * Council ruling U26: the server-ID check is only an accident guard (the ID is public and
 * can be replayed), so plain http additionally requires one of:
 *
 *  - The active VPN really carries this host (see [VpnMesh]): the host is a Tailscale /
 *    Meshnet mesh address AND the VPN's own routing table sends it into the tunnel through a
 *    mesh route. "Any VPN is on" is not enough: a commercial VPN on public Wi-Fi lets LAN
 *    traffic bypass the tunnel, which would hand the token to whatever device answers at
 *    the saved 192.168.x address on that network.
 *  - The listener switched on "Trusted home Wi-Fi" (default off) and the phone is on Wi-Fi.
 *
 * Otherwise the request goes out with no credentials (fail closed). The app keeps this
 * state current from ConnectivityManager (capabilities + link properties of the default
 * network), publishing VPN flag and routes together so they never describe two networks.
 */
object PrivateTransportPolicy {
    private class VpnState(val active: Boolean, val routes: List<VpnRoute>)

    @Volatile private var vpn = VpnState(false, emptyList())
    @Volatile var onWifi: Boolean = false
    @Volatile var trustHomeWifi: Boolean = false

    /** True while the default network is a VPN (any VPN; used only for UI / retry hints). */
    val vpnActive: Boolean get() = vpn.active

    /** Publishes the default network's VPN state and its routing table in one step. */
    fun setVpn(active: Boolean, routes: List<VpnRoute> = emptyList()) {
        vpn = VpnState(active, if (active) routes.toList() else emptyList())
    }

    /** True when the active VPN routes [host] into a mesh tunnel. */
    fun vpnCarries(host: String): Boolean {
        val v = vpn
        return v.active && VpnMesh.carries(host, v.routes)
    }

    /** May the token go over plain http to [host]? (The caller still checks it is the saved private IP.) */
    fun plainHttpAllowed(host: String): Boolean = vpnCarries(host) || (trustHomeWifi && onWifi)
}

/**
 * Adds Jellyfin / Emby and Cloudflare Access credentials as HEADERS, never in the URL.
 *
 * Register with addNetworkInterceptor (not addInterceptor): network interceptors
 * run on every hop, including redirects, so the host check applies to the host
 * actually being contacted. OkHttp strips Authorization on cross-host redirects
 * but NOT custom headers like CF-Access-Client-Secret.
 *
 * Credentials go over HTTPS, or over plain http only to the saved private-network IP
 * while PrivateTransportPolicy allows it.
 */
class SecureHeaderInterceptor(
    private val configProvider: () -> AuthConfig?,
    private val plainHttpAllowed: (String) -> Boolean = PrivateTransportPolicy::plainHttpAllowed
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val cfg = configProvider() ?: return chain.proceed(request)
        val headers = headersFor(cfg, request.url.isHttps, request.url.host, plainHttpAllowed(request.url.host))
        if (headers.isEmpty()) return chain.proceed(request)
        val builder = request.newBuilder()
        headers.forEach { (k, v) -> builder.header(k, v) }
        return chain.proceed(builder.build())
    }

    companion object {
        /** Pure decision (unit tested): which credential headers this hop may carry. */
        fun headersFor(cfg: AuthConfig, https: Boolean, host: String, plainHttpAllowed: Boolean): Map<String, String> {
            val privateHop = cfg.isPrivateJellyfinHost(host) && plainHttpAllowed
            if (!https && !privateHop) return emptyMap()
            val out = LinkedHashMap<String, String>()
            if (cfg.hasCloudflare && https && host.equals(cfg.tunnelHost, ignoreCase = true)) {
                out["CF-Access-Client-Id"] = cfg.cfClientId!!
                out["CF-Access-Client-Secret"] = cfg.cfClientSecret!!
            }
            if (cfg.hasJellyfin && ((https && host.equals(cfg.jellyfinHost, ignoreCase = true)) || privateHop)) {
                // Jellyfin reads Authorization; Emby reads X-Emby-Token. Both are headers, never URL parameters.
                out["Authorization"] = "MediaBrowser Client=\"AudioVerse\", Device=\"Android\", " +
                    "DeviceId=\"${cfg.deviceId}\", Version=\"0.12\", Token=\"${cfg.jellyfinToken}\""
                out["X-Emby-Token"] = cfg.jellyfinToken!!
            }
            return out
        }
    }
}
