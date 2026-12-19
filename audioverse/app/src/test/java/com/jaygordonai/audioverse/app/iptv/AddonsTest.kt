package com.jaygordonai.audioverse.app.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonsTest {
    private val manifestUrl = "https://addon.example.org/tv/manifest.json"
    private val manifest = """{"id":"org.example.tv","name":"Example TV","resources":["catalog",{"name":"stream","types":["tv"]}],"types":["tv"],
        "catalogs":[{"type":"tv","id":"all","name":"All","extra":[{"name":"genre","options":["News","Sports"]},{"name":"skip"}]},
                    {"type":"movie","id":"films","name":"Films"},
                    {"type":"channel","id":"by genre","name":"By genre","extra":[{"name":"genre","isRequired":true,"options":["Kids"]}]},
                    {"type":"tv","id":"search","name":"Search","extra":[{"name":"search","isRequired":true}]}]}"""

    @Test fun normalizesLinks() {
        assertEquals(manifestUrl, Addons.normalize("stremio://addon.example.org/tv/manifest.json"))
        assertEquals(manifestUrl, Addons.normalize("  $manifestUrl "))
        assertEquals(manifestUrl, Addons.normalize("$manifestUrl?x=1"))
        assertNull(Addons.normalize("http://addon.example.org/tv/manifest.json"))   // plain http refused
        assertNull(Addons.normalize("https://addon.example.org/list.m3u"))
        assertNull(Addons.normalize("https://user:pw@addon.example.org/manifest.json"))
        assertTrue(Addons.looksLikeAddon("http://x.org/manifest.json"))
        assertFalse(Addons.looksLikeAddon("https://x.org/get.php?username=a"))
    }

    @Test fun readsManifest() {
        val m = Addons.parseManifest(manifest, manifestUrl)
        assertEquals("Example TV", m.name)
        assertEquals("https://addon.example.org/tv", m.base)
        assertTrue(m.streams)
        assertEquals(listOf("all", "by genre", "search"), m.catalogs.map { it.id })   // movies skipped
        assertTrue(m.catalogs[0].canSkip); assertFalse(m.catalogs[0].genreRequired); assertEquals(listOf("News", "Sports"), m.catalogs[0].genres)
        assertTrue(m.catalogs[1].genreRequired)
        assertTrue(m.catalogs[2].otherRequired)
        assertEquals("https://addon.example.org/tv/catalog/channel/by%20genre/genre=Kids&skip=100.json", Addons.catalogUrl(m, m.catalogs[1], "Kids", 100))
        assertEquals("https://addon.example.org/tv/stream/tv/ustv%3Aabc.json", Addons.streamUrl(m.base, "tv", "ustv:abc"))
    }

    @Test fun walksCatalogsPagesAndGenres() {
        val m = Addons.parseManifest(manifest, manifestUrl)
        val asked = ArrayList<String>()
        val loaded = Addons.load(m) { url ->
            asked += url
            when {
                url.endsWith("/catalog/tv/all.json") -> """{"metas":[{"id":"a","name":"Alpha","genres":["News"],"streams":[{"url":"https://cdn.example.org/a.m3u8","name":"HD"}]},{"id":"b","name":"Beta","genre":"Sports"}]}"""
                url.endsWith("/catalog/tv/all/skip=2.json") -> """{"metas":[{"id":"b","name":"Beta again"},{"id":"c","name":"Gamma","streams":[{"infoHash":"abc"}]}]}"""
                url.endsWith("/catalog/tv/all/skip=4.json") -> """{"metas":[]}"""
                url.contains("/catalog/channel/by%20genre/genre=Kids") -> """{"metas":[{"id":"k","name":"Kids One"}]}"""
                else -> throw java.io.IOException("unexpected $url")
            }
        }
        assertEquals(listOf("Alpha", "Beta", "Gamma", "Kids One"), loaded.channels.map { it.name })
        assertEquals(listOf("News", "Sports", "All", "Kids"), loaded.channels.map { it.group })
        assertEquals("addon:tv/a", loaded.channels[0].url)
        assertEquals("https://cdn.example.org/a.m3u8", loaded.inline[0]!!.candidates.single().url)
        assertTrue(loaded.inline[0]!!.candidates.single().hls)
        assertEquals(1, loaded.inline[2]!!.torrent)
        assertEquals(0, loaded.failedPages)
        assertFalse(asked.any { it.contains("search") })
        assertEquals("tv" to "a", Addons.ref("addon:tv/a"))
    }

    @Test fun sortsStreamsAndExplainsFailures() {
        val d = Addons.parseStreams("""{"streams":[
            {"infoHash":"x"},{"ytId":"y"},{"externalUrl":"https://site.example"},{"url":"rtmp://live.example/x"},
            {"url":"http://192.168.1.1/admin"},{"url":"http://10.0.0.2:8181/channel/1"},
            {"url":"https://cdn.example.org/1.ts","title":"Backup\nline two","behaviorHints":{"proxyHeaders":{"request":{"User-Agent":"UA/1","Referer":"https://ref.example/","Cookie":"no"}}}},
            {"url":"http://cdn2.example.org/live.m3u8"}]}""")
        assertEquals(2, d.candidates.size)
        assertEquals("UA/1", d.candidates[0].userAgent); assertEquals("https://ref.example/", d.candidates[0].referrer)
        assertEquals("Backup", d.candidates[0].label); assertTrue(d.candidates[0].ts)
        assertEquals(1, d.torrent); assertEquals(1, d.youtube); assertEquals(1, d.web); assertEquals(1, d.otherScheme); assertEquals(2, d.local)
        val none = Addons.parseStreams("""{"streams":[{"infoHash":"x"},{"ytId":"y"}]}""")
        assertFalse(none.playable)
        assertTrue(none.message().contains("1 torrent")); assertTrue(none.message().contains("1 YouTube"))
        assertFalse(Addons.parseStreams("""{"streams":[]}""").playable)
    }

    @Test fun refusesUnconfiguredOrEmptyAddons() {
        val needsSetup = Addons.parseManifest("""{"id":"x","name":"X","catalogs":[{"type":"tv","id":"a"}],"behaviorHints":{"configurationRequired":true}}""", manifestUrl)
        assertTrue(runCatching { Addons.load(needsSetup) { "" } }.exceptionOrNull()!!.message!!.contains("set up"))
        val movies = Addons.parseManifest("""{"id":"x","name":"X","catalogs":[{"type":"movie","id":"a"}]}""", manifestUrl)
        assertTrue(runCatching { Addons.load(movies) { "" } }.exceptionOrNull()!!.message!!.contains("no TV"))
        assertTrue(runCatching { Addons.parseManifest("<html>", manifestUrl) }.isFailure)
    }

    @Test fun exportsAndImportsAddonLinksOnly() {
        val json = Addons.export(listOf("Example TV" to manifestUrl))
        assertEquals(listOf("Example TV" to manifestUrl), Addons.parseImport(json))
        val lines = Addons.parseImport("My TV, stremio://addon.example.org/tv/manifest.json\nhttp://bad.example/manifest.json\nhttps://x.example/list.m3u")
        assertEquals(listOf("My TV" to manifestUrl), lines)
    }

    @Test fun blocksHomeNetworkAddresses() {
        listOf("http://192.168.86.193:8181/x", "http://10.1.2.3/", "http://127.0.0.1/", "http://localhost/", "http://mac-mini.local/", "http://100.116.239.15:8096/",
            "http://172.20.0.1/", "http://router/", "http://[::1]/", "http://box.tailnet.ts.net/").forEach { assertTrue(it, Streams.isLocalHost(it)) }
        listOf("https://cdn.example.org/a.m3u8", "http://8.8.8.8/x", "http://172.32.0.1/", "https://fdn.example.com/").forEach { assertFalse(it, Streams.isLocalHost(it)) }
    }
}
