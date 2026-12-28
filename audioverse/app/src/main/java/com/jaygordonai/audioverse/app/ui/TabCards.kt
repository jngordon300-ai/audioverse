package com.jaygordonai.audioverse.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.player.Screen
import com.jaygordonai.audioverse.app.theme.AV

/**
 * One quick card per tab: what it does and how to use its main features.
 * A card shows by itself the first time its tab opens, and again only when its text changes
 * (so an update that adds features re-introduces just the tabs that changed).
 * Tapping the tab you're already on brings it back.
 */
data class TabCard(val title: String, val intro: String, val points: List<Pair<String, String>>, val chapter: String)

object TabCards {
    private val cards: Map<Screen, TabCard> = mapOf(
        Screen.LIBRARY to TabCard(
            "Library", "Everything on your phone and the folders you add.",
            listOf(
                "Play" to "Tap a song; the rest of the list becomes the queue.",
                "Add folder" to "Folders › Add folder to bring in a USB drive or any folder.",
                "Playlists" to "Long-press a song › Add to playlist.",
                "Files" to "Photos, videos and audio with full-screen preview, share and recycle bin.",
                "Capture" to "Share a video link to AudioVerse to save it (only what you own or may save)."
            ), "Library, Files and Capture"
        ),
        Screen.RADIO to TabCard(
            "Radio", "TRANSMISSION stations, worldwide search and your own list.",
            listOf(
                "Discover" to "Search by name, or a country code plus a genre: US jazz, JM reggae.",
                "My Stations" to "Tap ☆ to save; Add puts in any stream link.",
                "Record" to "Tap Record while a station plays (up to 3 hours, for personal listening).",
                "Sleep" to "Stop playing after 15, 30, 60 or 90 minutes."
            ), "Radio"
        ),
        Screen.NOW_PLAYING to TabCard(
            "Playing", "What's on now, and what's next.",
            listOf(
                "Controls" to "Play, skip, seek, shuffle and repeat; lock-screen controls work too.",
                "Queue" to "See and reorder what plays next.",
                "Song ID" to "Name the song playing around you."
            ), "Getting started"
        ),
        Screen.DJ to TabCard(
            "DJ", "Two decks and a crossfader. Turn the phone sideways.",
            listOf(
                "Load" to "BROWSER › LOAD to a deck, or +Q A / +Q B to queue.",
                "Cues & loops" to "Pads 1–8 set and jump to cues; IN / OUT / LOOP for loops; SYNC matches tempo.",
                "AUTOPILOT" to "Mixes into the other deck near each song's end and loads the next from its queue.",
                "MIX PROGRAM" to "Set MIX OUT (red) and MIX IN (green); the handover runs itself at that moment.",
                "CRATES" to "Save, share and import song lists, matched to your music."
            ), "DJ"
        ),
        Screen.STUDIO to TabCard(
            "Studio", "Podcast-style recording on your phone.",
            listOf(
                "Record" to "Your mic over a music bed of your choice.",
                "Pads" to "10–20 second sound pads to drop in while you talk."
            ), "Studio"
        ),
        Screen.VIDEO to TabCard(
            "Video & TV", "Watch videos, cut clips and watch live TV from every source.",
            listOf(
                "Watch" to "Phone videos and links; speed, ±10 s, subtitles, resume where you stopped.",
                "Edit" to "Mark start / End to cut clips; the original is never changed.",
                "Ringside" to "Your private wrestling archive. Matches connects your own videos to the people in it, with resume and bookmarks.",
                "TV sources" to "Chips at the top: free lists, your M3U, Xtream login, add-ons, Antenna · Tablo, Home TV.",
                "+ Add" to "M3U link / file, Xtream login (Test connection, then Save) or Add-on (…/manifest.json).",
                "Check channels" to "Dots show working, offline or no playable stream.",
                "Fallback" to "Channels with several feeds try the next one by themselves.",
                "Guide" to "Xtream guides load on their own; Guide link adds one to any list. Tablo has a 4-hour grid.",
                "TV Mode" to "Full screen with a remote: ▲▼ channel, OK info then guide, ◀ last, type a number. One guide for all your sources.",
                "Phone remote" to "TV Mode › Control a TV turns this phone into the remote for AudioVerse on your TV."
            ), "TV"
        ),
        Screen.BOOKS to TabCard(
            "Books", "Your EPUB books and PDF magazines, and this app's manual.",
            listOf(
                "+ Add" to "Pick a folder of books; AudioVerse sees only that folder.",
                "Organise" to "Favorites, shelves, and group by folder or author.",
                "Manual" to "AudioVerse Manual is always here under Built in, updated with each version."
            ), "Books"
        ),
        Screen.SOUND to TabCard(
            "Sound", "Make everything sound right.",
            listOf(
                "EQ" to "10 bands with presets; Save mine keeps your own; Flat resets.",
                "ReplayGain" to "Evens out loudness between songs.",
                "Mono" to "Both ears get both channels (one earbud, mono speaker)."
            ), "Sound"
        )
    )

    fun forScreen(s: Screen): TabCard? = cards[s]

    private fun prefs(c: Context) = c.getSharedPreferences("audioverse_tab_cards", Context.MODE_PRIVATE)
    private fun stamp(card: TabCard) = (card.title + card.intro + card.points.joinToString()).hashCode()
    fun shouldShow(c: Context, s: Screen): Boolean = cards[s]?.let { prefs(c).getInt(s.name, 0) != stamp(it) } ?: false
    fun markSeen(c: Context, s: Screen) { cards[s]?.let { prefs(c).edit().putInt(s.name, stamp(it)).apply() } }
}

@Composable
fun TabCardDialog(card: TabCard, onManual: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AV.Surface,
        title = { Text(card.title, color = AV.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(card.intro, color = AV.TextMuted, fontSize = 14.sp)
                card.points.forEach { (k, v) ->
                    Row {
                        Text(k, color = AV.Amber, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
                        Text(v, color = AV.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    }
                }
                Text("Tap this tab again at the bottom to see this card any time.", color = AV.TextMuted, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Got it", color = AV.Amber) } },
        dismissButton = { TextButton(onClick = onManual) { Text("Open manual", color = AV.Amber) } }
    )
}
