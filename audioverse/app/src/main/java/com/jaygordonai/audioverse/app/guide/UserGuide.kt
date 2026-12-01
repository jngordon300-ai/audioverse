package com.jaygordonai.audioverse.app.guide

import android.content.Context

/** One chapter of the built-in user guide: a Markdown file in assets/guide. */
data class GuideChapter(val file: String, val number: Int, val title: String)

/**
 * The user guide that ships inside the APK (assets/guide/NN-name.md). Read-only, offline, and
 * written for anyone who installs the app, so it holds no addresses, keys or personal details.
 */
object UserGuide {
    private const val DIR = "guide"

    /** Name of the built-in Bookshelf shelf that holds the guide. */
    const val SHELF = "AudioVerse guide"

    fun chapters(c: Context): List<GuideChapter> = try {
        (c.assets.list(DIR) ?: emptyArray())
            .filter { it.endsWith(".md") }
            .sorted()
            .mapIndexed { i, f -> GuideChapter(f, f.takeWhile { it.isDigit() }.toIntOrNull() ?: (i + 1), titleOf(read(c, f), f)) }
    } catch (_: Exception) { emptyList() }

    fun read(c: Context, file: String): String {
        if (file.contains('/') || !file.endsWith(".md")) return "" // only our own folder
        return try { c.assets.open("$DIR/$file").bufferedReader().use { it.readText() } } catch (_: Exception) { "" }
    }

    /** First "# " heading, else the file name tidied. */
    fun titleOf(md: String, file: String): String =
        md.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.let { Markdown.plain(it).trim() }
            ?: file.removeSuffix(".md").dropWhile { it.isDigit() || it == '-' }.replace('-', ' ').replaceFirstChar { it.uppercase() }
}
