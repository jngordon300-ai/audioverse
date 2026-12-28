package com.jaygordonai.audioverse.app.video

import org.junit.Assert.*
import org.junit.Test

class ResumeRulesTest {
    @Test fun placesFromOlderVersionsStillWork() { assertEquals(Resume(61_000), ResumeRules.parse(61_000L)); assertNull(ResumeRules.parse("junk")); assertNull(ResumeRules.parse(3)); assertNull(ResumeRules.parse("-4|1|1|0")) }
    @Test fun roundTrip() { val r = Resume(61_000, 90_000, 5, true); assertEquals(r, ResumeRules.parse(ResumeRules.text(r))) }
    @Test fun rules() {
        assertNull("the first seconds don't count", ResumeRules.update(null, 4_000, 60_000, 1))
        assertEquals(Resume(30_000, 60_000, 1), ResumeRules.update(null, 30_000, 60_000, 1))
        assertEquals("the end means watched", Resume(0, 60_000, 2, true), ResumeRules.update(Resume(30_000), 55_000, 60_000, 2))
        assertEquals("watching again keeps the tick", Resume(20_000, 60_000, 3, true), ResumeRules.update(Resume(0, 60_000, 2, true), 20_000, 60_000, 3))
        assertEquals("unknown length", Resume(20_000, 0, 3), ResumeRules.update(null, 20_000, 0, 3))
    }
    @Test fun theOldestAreForgottenFirst() { val m = (1..12).associate { "u$it" to Resume(9_000, 0, 100L - it) }; assertEquals(setOf("u11", "u12"), ResumeRules.drop(m, 10)); assertTrue(ResumeRules.drop(m, 12).isEmpty()) }
    @Test fun longAddressesDoNotCollide() { val a = "content://x/" + "%20".repeat(300); assertNotEquals(ResumeRules.key(a + "1"), ResumeRules.key(a + "2")); assertTrue(ResumeRules.key(a).length <= 500); assertEquals("short", ResumeRules.key("short")) }
}
