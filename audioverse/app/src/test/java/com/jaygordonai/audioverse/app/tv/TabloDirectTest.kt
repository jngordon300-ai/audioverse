package com.jaygordonai.audioverse.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabloDirectTest {
    @Test fun channelNumbers() {
        assertEquals("3.1", TabloDirect.displayNumber("311", true))
        assertEquals("10.1", TabloDirect.displayNumber("1011", true))
        assertEquals("29.1", TabloDirect.displayNumber("2911", true))
        assertEquals("57.2", TabloDirect.displayNumber("5721", true))
        assertEquals("50411", TabloDirect.displayNumber("50411", false))
    }

    @Test fun onlyPrivateAddresses() {
        listOf("192.168.86.193", "192.168.86.193:8181", "10.0.0.5", "172.20.1.1", "100.101.102.103:8181", "mac-mini.local", "mac-mini.tailnet.ts.net", "localhost", "macmini")
            .forEach { assertTrue(it, TabloDirect.isPrivate(it)) }
        assertTrue(TabloDirect.isPrivate("100.116.239.15:8181")); assertTrue(TabloDirect.isPrivate("192.168.1.90:8181"))
        listOf("8.8.8.8", "media.jaygordonai.com", "100.200.1.1", "172.32.0.1", "evil.com:8181")
            .forEach { assertFalse(it, TabloDirect.isPrivate(it)) }
        assertEquals("http://192.168.1.2:8181", TabloDirect.base("192.168.1.2"))
        assertEquals("http://192.168.1.2:9000", TabloDirect.base("192.168.1.2:9000"))
    }

    @Test fun categories() {
        assertEquals("Local antenna", TabloDirect.category("NBC", true))
        assertEquals("News", TabloDirect.category("CNNHEADLINES", false))
        assertEquals("Sports", TabloDirect.category("NASCAR", false))
        assertEquals("Español", TabloDirect.category("UNI", true))
        assertEquals("Movies", TabloDirect.category("MVIES", true))
        assertEquals("Tablo streaming", TabloDirect.category("WELCOMEHOME", false))
    }
}
