package com.jaygordonai.audioverse.app.songid

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jaygordonai.audioverse.app.player.PlayerUi

/**
 * "Ask Claude: what song is this?"
 *
 * Claude can't listen to audio, so the song is named first, then the question goes to Claude:
 * 1. What AudioVerse itself is playing is known already (file tags, or the station's song title).
 * 2. Music around you is identified by Shazam (or Google's "Search a song" if Shazam isn't there).
 * 3. The named song is handed to the Claude app (or claude.ai) as a prefilled question to review
 *    and send. Nothing is sent anywhere until the listener presses Send in Claude.
 */
object SongId {

    const val SHAZAM = "com.shazam.android"

    data class Known(val title: String, val artist: String?, val source: String)

    /** The song AudioVerse is playing right now, if it has a name. */
    fun known(s: PlayerUi): Known? {
        val t = s.nowPlaying ?: return null
        if (t.live) {
            val st = s.streamTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            // ICY titles are usually "Artist - Title"
            val parts = st.split(" - ", limit = 2)
            return if (parts.size == 2) Known(parts[1].trim(), parts[0].trim(), "from ${t.title}") else Known(st, null, "from ${t.title}")
        }
        val artist = t.artist.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) && !it.startsWith("Unknown", true) }
        return Known(t.title, artist, "from your library")
    }

    /** The question for Claude. Asks about the song, not for its lyrics. */
    fun question(title: String, artist: String?): String {
        val who = if (artist.isNullOrBlank()) "\"$title\"" else "\"$title\" by $artist"
        return "What song is this? I'm listening to $who. Tell me about it: who made it, the album and year, " +
            "the story or sample behind it, and three similar songs I might like."
    }

    /** Opens Claude with [q] typed in (not sent). App first, then claude.ai in the browser. */
    fun askClaude(context: Context, q: String) {
        val enc = Uri.encode(q.take(2000))
        val tries = listOf("claude://claude.ai/new?q=$enc", "https://claude.ai/new?q=$enc")
        for (u in tries) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) { }
        }
    }

    fun hasShazam(context: Context): Boolean = context.packageManager.getLaunchIntentForPackage(SHAZAM) != null

    /**
     * Music around you: opens Shazam (tap its button to listen), else Google's "Search a song",
     * else Shazam's page in the Play Store. Returns which one opened.
     */
    fun identifyAround(context: Context): String {
        context.packageManager.getLaunchIntentForPackage(SHAZAM)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "Shazam"
        }
        try {
            context.startActivity(Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Google"
        } catch (_: Exception) { }
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHAZAM")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$SHAZAM")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return "Play Store"
    }
}
