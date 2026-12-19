package com.jaygordonai.audioverse.app.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Every release ships a manual that matches it: the app's versionName, the manual source's version
 * and the built manual in assets must agree. If this fails, edit docs/manual/AudioVerse-Manual.md
 * (version + what's new) and run `python3 tools/make_manual.py`.
 */
class ManualTest {
    private val app = File(".").absoluteFile.let { d -> if (File(d, "build.gradle.kts").exists() && File(d, "src/main").exists()) d else File(d, "app") }

    @Test fun manualMatchesAppVersion() {
        val versionName = Regex("versionName\\s*=\\s*\"([^\"]+)\"").find(File(app, "build.gradle.kts").readText())!!.groupValues[1]
        val src = File(app, "../../docs/manual/AudioVerse-Manual.md").readText()
        val srcVersion = Regex("(?m)^version:\\s*(\\S+)").find(src)!!.groupValues[1]
        val built = Regex("\"version\":\\s*\"([^\"]+)\"").find(File(app, "src/main/assets/manual/manual.json").readText())!!.groupValues[1]
        assertEquals("Manual source version must match the app (update docs/manual/AudioVerse-Manual.md)", versionName, srcVersion)
        assertEquals("Built manual is out of date (run python3 tools/make_manual.py)", versionName, built)
        val minor = versionName.substringBefore("-").split('.').take(2).joinToString(".")
        assertTrue("What's new should mention $minor", src.contains("### $minor"))
    }

    @Test fun manualIsAValidEpub() {
        ZipFile(File(app, "src/main/assets/manual/AudioVerse-Manual.epub")).use { z ->
            assertEquals("mimetype", z.entries().nextElement().name)
            assertTrue(z.getEntry("OEBPS/content.opf") != null && z.getEntry("OEBPS/cover.png") != null && z.getEntry("OEBPS/nav.xhtml") != null)
        }
    }
}
