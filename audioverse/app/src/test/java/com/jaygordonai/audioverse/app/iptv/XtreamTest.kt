package com.jaygordonai.audioverse.app.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamTest {
    private val login = Xtream.Login("http://panel.example.net:8080", "jay user", "p@ss/word")

    @Test fun normalizesServer() {
        assertEquals("http://panel.example.net:8080", Xtream.normalizeServer("panel.example.net:8080/"))
        assertEquals("https://panel.example.net", Xtream.normalizeServer("https://panel.example.net/player_api.php"))
        assertNull(Xtream.normalizeServer("ftp://panel.example.net"))
        assertNull(Xtream.normalizeServer("http://u:p@panel.example.net"))
        assertNull(Xtream.normalizeServer(""))
    }

    @Test fun recognisesGetPhpLinks() {
        val l = Xtream.fromGetPhp("http://panel.example.net:8080/get.php?username=jay%20user&password=p%40ss%2Fword&type=m3u_plus&output=ts")!!
        assertEquals(login, l)
        assertNull(Xtream.fromGetPhp("http://panel.example.net/playlist.m3u"))
        assertNull(Xtream.fromGetPhp("http://panel.example.net/get.php?username=a"))
    }

    @Test fun buildsUrlsWithEscapedLogin() {
        assertEquals("http://panel.example.net:8080/player_api.php?username=jay+user&password=p%40ss%2Fword&action=get_live_streams", Xtream.apiUrl(login, "get_live_streams"))
        assertEquals("http://panel.example.net:8080/live/jay%20user/p%40ss%2Fword/42.m3u8", Xtream.liveUrl(login, "42", "m3u8"))
        assertEquals(login, Xtream.fromJson(login.toJson()))
        assertFalse(login.toString().contains("p@ss")); assertFalse(login.toString().contains("jay"))
        assertTrue(login.plainHttp)
    }

    @Test fun readsAccountAndChannels() {
        val a = Xtream.parseAccount("""{"user_info":{"auth":1,"status":"Active","exp_date":"4102444800","max_connections":"2","active_cons":"1","allowed_output_formats":["m3u8","ts"]},"server_info":{}}""")
        assertTrue(a.active); assertFalse(a.expired); assertEquals(2, a.maxConnections)
        assertTrue(a.summary().contains("1 of 2 connections in use"))
        assertTrue(runCatching { Xtream.parseAccount("""{"user_info":{"auth":0}}""") }.exceptionOrNull()!!.message!!.contains("Wrong username"))
        assertTrue(runCatching { Xtream.parseAccount("<html>") }.isFailure)
        val cats = Xtream.parseCategories("""[{"category_id":"1","category_name":"US | News"},{"category_id":"2","category_name":""}]""")
        val r = Xtream.parseLive("""[{"name":"CNN","stream_id":42,"category_id":"1","epg_channel_id":"CNN.us"},{"name":"No id"},{"name":"Mystery","stream_id":"7","category_id":"9"}]""", login, cats, a)
        assertEquals(listOf("CNN", "Mystery"), r.channels.map { it.name })
        assertEquals(listOf("US | News", "Other"), r.channels.map { it.group })
        assertEquals("CNN.us", r.channels[0].tvgId)
        assertTrue(r.channels[0].url.endsWith("/42.m3u8"))
        assertEquals(1, r.skipped)
    }

    @Test fun fallsBackBetweenHlsAndTs() {
        val c = Xtream.candidates("http://p.example/live/u/p/42.m3u8")
        assertEquals(listOf("http://p.example/live/u/p/42.m3u8", "http://p.example/live/u/p/42.ts"), c.map { it.url })
        assertTrue(c[0].hls); assertTrue(c[1].ts)
        assertEquals(1, Xtream.candidates("http://p.example/live/u/p/42").size)
    }
}
