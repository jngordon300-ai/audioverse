package com.jaygordonai.audioverse.app.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.StringReader

class EpgTest {
    private val xml = """<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="CNN.us"><display-name>CNN</display-name></channel>
  <programme start="20261216200000 +0000" stop="20261216210000 +0000" channel="CNN.us"><title lang="en">Evening News</title></programme>
  <programme start="20261216210000 +0000" stop="20261216220000 +0000" channel="cnn.US"><title>Late &amp; Live</title><title lang="es">Otro</title></programme>
  <programme start="20261210210000 +0000" stop="20261210220000 +0000" channel="CNN.us"><title>Old</title></programme>
  <programme start="20261216200000 +0000" stop="20261216210000 +0000" channel="Other.us"><title>Not wanted</title></programme>
</tv>"""

    @Test fun keepsWantedChannelsInWindow() {
        val p = KXmlParser().apply { setInput(StringReader(xml)) }
        val now = 1797451200000L // 2026-12-16 20:00 UTC
        val g = Epg.parse(p, setOf("cnn.us"), now - 3_600_000, now + 12 * 3_600_000)
        assertEquals(listOf("Evening News", "Late & Live"), g["cnn.us"]!!.map { it.title })
        assertNull(g["other.us"])
        val line = Epg.nowNext(g["cnn.us"], now + 60_000) { "9:00 PM" }
        assertEquals("Now: Evening News · Next 9:00 PM Late & Live", line)
        assertNull(Epg.nowNext(null, now) { "" })
    }
}
