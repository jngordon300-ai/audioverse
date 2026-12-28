package com.jaygordonai.audioverse.app.video

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where a video was left. [pos] is 0 once it has been watched to the end. */
data class Resume(val pos: Long, val dur: Long = 0, val at: Long = 0, val done: Boolean = false)

/** Pure rules (unit tested). */
object ResumeRules {
    const val MAX = 1000

    /** One key per address. Very long addresses keep a fingerprint, so two of them can't share a place. */
    fun key(uri: String): String = if (uri.length <= 500) uri else uri.take(440) + "#" + java.security.MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    /** Versions before 0.26.0 saved only the position, as a number. */
    fun parse(v: Any?): Resume? = when (v) {
        is Long -> Resume(v)
        is String -> v.split('|').let { p -> val pos = p.getOrNull(0)?.toLongOrNull(); if (pos == null || pos < 0) null else Resume(pos, p.getOrNull(1)?.toLongOrNull() ?: 0, p.getOrNull(2)?.toLongOrNull() ?: 0, p.getOrNull(3) == "1") }
        else -> null
    }
    fun text(r: Resume) = "${r.pos}|${r.dur}|${r.at}|${if (r.done) 1 else 0}"

    /** The new place, or null to leave what's saved alone (the first 5 seconds don't count). */
    fun update(old: Resume?, pos: Long, dur: Long, now: Long): Resume? = when {
        dur > 0 && pos > dur - 10_000 && pos > 5_000 -> Resume(0, dur, now, done = true)
        pos > 5_000 -> Resume(pos, dur.coerceAtLeast(0), now, old?.done == true)
        else -> null
    }

    /** The places to forget when there are too many: the longest untouched first. */
    fun drop(all: Map<String, Resume>, max: Int = MAX): Set<String> = if (all.size <= max) emptySet() else all.entries.sortedBy { it.value.at }.take(all.size - max).map { it.key }.toSet()
}

/** Remembers where each video was left. On this device only. */
object WatchResume {
    private val _all = MutableStateFlow<Map<String, Resume>>(emptyMap())
    /** By [ResumeRules.key]. */
    val all = _all.asStateFlow()
    private var loaded = false
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("watch_resume", Context.MODE_PRIVATE)

    @Synchronized fun load(c: Context) {
        if (loaded) return
        loaded = true; _all.value = prefs(c).all.mapNotNull { (k, v) -> ResumeRules.parse(v)?.let { k to it } }.toMap()
    }

    fun get(c: Context, uri: String): Resume? { load(c); return _all.value[ResumeRules.key(uri)] ?: _all.value[uri.take(500)] }

    fun save(c: Context, uri: String, pos: Long, dur: Long) {
        val r = ResumeRules.update(get(c, uri), pos, dur, System.currentTimeMillis()) ?: return
        val k = ResumeRules.key(uri); val old = _all.value; val drop = ResumeRules.drop(old + (k to r)) - k
        _all.update { it - drop + (k to r) }
        prefs(c).edit().apply { putString(k, ResumeRules.text(r)); drop.forEach { remove(it) } }.apply()
    }
}
