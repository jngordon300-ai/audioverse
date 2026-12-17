package com.jaygordonai.audioverse.app.iptv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Xtream Codes ("XC API") provider login: server + username + password.
 * The login is stored encrypted (SecretPrefs) and only ever sent to the provider's own server.
 * Every stream link contains it (that's how the format works), so links stay in memory and off screen.
 */
object Xtream {
    data class Login(val server: String, val user: String, val pass: String) {
        override fun toString() = "Xtream.Login($server)" // never the username or password
        fun toJson(): String = JSONObject().put("server", server).put("user", user).put("pass", pass).toString()
        val plainHttp get() = server.startsWith("http://", true)
    }

    class XtreamError(msg: String) : IOException(msg)

    fun fromJson(s: String): Login? = try { JSONObject(s).let { Login(it.getString("server"), it.getString("user"), it.getString("pass")) } } catch (_: Exception) { null }

    /**
     * "host:port", "http://host:port/" or a pasted link → "scheme://host[:port]" (no path).
     * No scheme means http, which is what most panels use; the screen warns about it.
     */
    fun normalizeServer(input: String): String? {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "http://$s"
        val u = try { URI(s) } catch (_: Exception) { return null }
        val scheme = u.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = u.host ?: return null
        if (u.userInfo != null) return null
        return scheme + "://" + host + (if (u.port > 0) ":${u.port}" else "")
    }

    /** Recognises a pasted provider link like http://host:port/get.php?username=…&password=…&type=m3u_plus. */
    fun fromGetPhp(link: String): Login? {
        val u = try { URI(link.trim()) } catch (_: Exception) { return null }
        val path = u.rawPath ?: return null
        if (!path.endsWith("/get.php") && !path.endsWith("/player_api.php")) return null
        val q = (u.rawQuery ?: return null).split('&').associate { p -> p.substringBefore('=').lowercase() to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }
        val user = q["username"]?.takeIf { it.isNotEmpty() } ?: return null
        val pass = q["password"]?.takeIf { it.isNotEmpty() } ?: return null
        val server = normalizeServer((u.scheme ?: "http") + "://" + u.host + (if (u.port > 0) ":${u.port}" else "")) ?: return null
        return Login(server, user, pass)
    }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun p(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun apiUrl(l: Login, action: String? = null) = "${l.server}/player_api.php?username=${q(l.user)}&password=${q(l.pass)}" + (action?.let { "&action=$it" } ?: "")
    fun epgUrl(l: Login) = "${l.server}/xmltv.php?username=${q(l.user)}&password=${q(l.pass)}"
    fun liveUrl(l: Login, streamId: String, ext: String) = "${l.server}/live/${p(l.user)}/${p(l.pass)}/${p(streamId)}.$ext"

    data class Account(val active: Boolean, val status: String, val expires: Long?, val maxConnections: Int?, val activeConnections: Int?, val formats: List<String>) {
        /** e.g. "Active · expires Mar 1, 2027 · 1 of 2 connections in use". */
        fun summary(): String = listOfNotNull(
            status.ifEmpty { if (active) "Active" else "Inactive" },
            expires?.let { "expires " + SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(it)) } ?: "no expiry date given",
            if (maxConnections != null) "${activeConnections ?: 0} of $maxConnections connection" + (if (maxConnections == 1) "" else "s") + " in use" else null
        ).joinToString(" · ")
        val expired get() = expires != null && expires < System.currentTimeMillis()
    }

    /** Reads player_api.php's answer to a plain login call. */
    fun parseAccount(json: String): Account {
        val o = try { JSONObject(json) } catch (e: Exception) { throw XtreamError("The server didn't answer like an Xtream Codes panel. Check the server address.") }
        val u = o.optJSONObject("user_info") ?: throw XtreamError("The server didn't return an account. Check the server address.")
        if (u.optInt("auth", 1) == 0) throw XtreamError("Wrong username or password.")
        val status = u.optString("status")
        val exp = u.optString("exp_date").toLongOrNull()?.takeIf { it > 0 }?.times(1000)
        val formats = u.optJSONArray("allowed_output_formats")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
        return Account(status.equals("Active", true), status, exp, u.optString("max_connections").toIntOrNull(), u.optString("active_cons").toIntOrNull(), formats)
    }

    fun parseCategories(json: String): Map<String, String> = try {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optString("category_id") to it.optString("category_name").ifBlank { "Other" }.take(40) }
    } catch (_: Exception) { emptyMap() }

    /** Live channels as a playlist. The link is the HLS form; [candidates] adds MPEG-TS as the fallback. */
    fun parseLive(json: String, l: Login, categories: Map<String, String>, account: Account?, limit: Int = M3uParser.DEFAULT_LIMIT): M3uResult {
        val a = try { JSONArray(json) } catch (e: Exception) { throw XtreamError("The provider's channel list couldn't be read.") }
        val out = ArrayList<IptvChannel>(); var skipped = 0
        val ext = preferredExt(account)
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("stream_id").ifEmpty { skipped++; null } ?: continue
            if (out.size >= limit) return M3uResult(out, truncated = true, skipped = skipped)
            out += IptvChannel(out.size, o.optString("name").ifBlank { "Channel ${out.size + 1}" }.trim().take(80), liveUrl(l, id, ext),
                categories[o.optString("category_id")] ?: "Other", o.optString("epg_channel_id").takeIf { it.isNotBlank() })
        }
        return M3uResult(out, truncated = false, skipped = skipped)
    }

    private fun preferredExt(a: Account?): String = when {
        a == null || a.formats.isEmpty() || "m3u8" in a.formats -> "m3u8"
        "ts" in a.formats -> "ts"
        else -> "m3u8"
    }

    /** HLS first, then MPEG-TS (or the other way round), so a channel that fails one way tries the other. */
    fun candidates(url: String): List<StreamCandidate> {
        val alt = when {
            url.endsWith(".m3u8") -> url.removeSuffix(".m3u8") + ".ts"
            url.endsWith(".ts") -> url.removeSuffix(".ts") + ".m3u8"
            else -> null
        }
        return listOfNotNull(Streams.candidate(url, if (url.endsWith(".ts")) "MPEG-TS" else "HLS"), alt?.let { Streams.candidate(it, if (it.endsWith(".ts")) "MPEG-TS" else "HLS") })
    }
}
