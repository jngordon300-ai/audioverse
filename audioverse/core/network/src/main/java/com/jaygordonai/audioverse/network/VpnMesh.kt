package com.jaygordonai.audioverse.network

/**
 * One route from the active VPN network's routing table, as Android reports it in
 * LinkProperties. [excluded] marks a route the VPN carves OUT of the tunnel (RTN_THROW /
 * RTN_UNREACHABLE, e.g. VpnService.Builder.excludeRoute): traffic matching it bypasses the VPN.
 */
data class VpnRoute(val prefix: String, val excluded: Boolean = false)

/**
 * Decides whether the active VPN really carries traffic to a private host (fix for the
 * "any VPN counts" gap in U26).
 *
 * The old rule trusted any VPN. A commercial VPN on public Wi-Fi usually lets LAN traffic
 * bypass the tunnel, so a plain-http request to a saved 192.168.x address went out on the
 * café network to whatever device answered there, token included. Now the VPN only counts
 * when BOTH hold:
 *
 *  1. The host sits inside a VPN-mesh range (Tailscale / Meshnet CGNAT 100.64.0.0/10, or
 *     Tailscale's IPv6 ULA fd7a:115c:a1e0::/48). Home-LAN ranges (10/8, 172.16/12,
 *     192.168/16) never qualify through a VPN; they still need the "Trusted home Wi-Fi"
 *     opt-in.
 *  2. The VPN's own routing table sends that host into the tunnel through a route that lies
 *     inside the same mesh range. A catch-all (0.0.0.0/0, the OpenVPN 0/1 + 128/1 split,
 *     ::/0) does not count, because a full-tunnel commercial VPN would carry 100.x traffic
 *     to its provider's network, not to the listener's Mac Mini. The most specific matching
 *     route decides, so an excluded route that carves the host out wins.
 *
 * Pure Kotlin and DNS-free: only literal IPs are parsed, a hostname never qualifies.
 */
object VpnMesh {
    private val MESH_RANGES: List<Prefix> = listOfNotNull(
        Prefix.parse("100.64.0.0/10"),
        Prefix.parse("fd7a:115c:a1e0::/48")
    )

    /** True only when [host] is a mesh address that the VPN routes into its tunnel. */
    fun carries(host: String, routes: List<VpnRoute>): Boolean {
        val addr = Ip.parse(host) ?: return false
        val mesh = MESH_RANGES.firstOrNull { it.contains(addr) } ?: return false
        val best = routes
            .mapNotNull { r -> Prefix.parse(r.prefix)?.let { it to r.excluded } }
            .filter { (p, _) -> p.contains(addr) }
            .maxByOrNull { (p, _) -> p.length }
            ?: return false
        val (prefix, excluded) = best
        if (excluded) return false
        // The route must be the mesh's own route (or narrower), never a catch-all that only
        // happens to cover the mesh.
        return prefix.length >= mesh.length && mesh.contains(prefix.address)
    }

    /** An IP network: [address] bytes (4 or 16) and a prefix [length]. */
    internal class Prefix(val address: ByteArray, val length: Int) {
        fun contains(other: ByteArray): Boolean {
            if (other.size != address.size) return false
            var bits = length
            var i = 0
            while (bits > 0) {
                val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
                if ((address[i].toInt() and mask) != (other[i].toInt() and mask)) return false
                bits -= 8; i++
            }
            return true
        }

        companion object {
            fun parse(s: String): Prefix? {
                val slash = s.lastIndexOf('/')
                if (slash <= 0) return null
                val addr = Ip.parse(s.substring(0, slash)) ?: return null
                val len = s.substring(slash + 1).toIntOrNull() ?: return null
                if (len < 0 || len > addr.size * 8) return null
                return Prefix(addr, len)
            }
        }
    }

    /** Literal IPv4 / IPv6 parser. Never resolves names. */
    internal object Ip {
        fun parse(raw: String): ByteArray? {
            var h = raw.trim().removePrefix("[").removeSuffix("]")
            h = h.substringBefore('%') // drop an IPv6 zone id
            if (h.isEmpty()) return null
            return if (h.contains(':')) v6(h) else v4(h)
        }

        private fun v4(h: String): ByteArray? {
            val p = h.split('.')
            if (p.size != 4) return null
            val out = ByteArray(4)
            for (i in 0..3) {
                val s = p[i]
                if (s.isEmpty() || s.length > 3 || !s.all { it in '0'..'9' }) return null
                if (s.length > 1 && s[0] == '0') return null // no octal-looking tricks
                val n = s.toInt()
                if (n > 255) return null
                out[i] = n.toByte()
            }
            return out
        }

        private fun v6(h: String): ByteArray? {
            if (!h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return null
            val dbl = h.indexOf("::")
            if (dbl != h.lastIndexOf("::")) return null
            val head = if (dbl >= 0) h.substring(0, dbl) else h
            val tail = if (dbl >= 0) h.substring(dbl + 2) else ""
            val headGroups = groups(head) ?: return null
            val tailGroups = groups(tail) ?: return null
            val total = headGroups.size + tailGroups.size
            val words = when {
                dbl >= 0 && total <= 7 -> headGroups + List(8 - total) { 0 } + tailGroups
                dbl < 0 && total == 8 -> headGroups
                else -> return null
            }
            val out = ByteArray(16)
            words.forEachIndexed { i, w -> out[2 * i] = (w shr 8).toByte(); out[2 * i + 1] = w.toByte() }
            return out
        }

        /** Hex groups; the last group may be an embedded dotted IPv4 (counts as two). */
        private fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val raw = part.split(':')
            val out = ArrayList<Int>()
            raw.forEachIndexed { i, g ->
                if (g.contains('.')) {
                    if (i != raw.lastIndex) return null
                    val b = v4(g) ?: return null
                    out += ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
                    out += ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
                } else {
                    if (g.isEmpty() || g.length > 4) return null
                    out += g.toIntOrNull(16) ?: return null
                }
            }
            return out
        }
    }
}
