# AudioVerse

Personal audiophile and DJ platform for Android (Samsung Galaxy S26 Ultra + Galaxy Buds 4 Pro).

**Modules:** AudioVerse Player · AudioVerse DJ · AudioVerse Radio · AudioVerse Studio (future AI stems) · AudioVerse Server (Mac Mini companion)

Architecture: *AudioVerse — Architecture Plan v1.2* (claude.ai doc). Engine: AndroidX Media3, with libVLC as a fallback backend later on.

## Current build: v0.16.8-alpha

v0.16.8: **Home TV keeps playing through hiccups.** Segment loads are retried, falling behind live jumps back to live, and a dropped stream re-tunes quietly up to 3 times ("Reconnecting… 1/3") instead of stopping with an error.

### v0.16.7-alpha

v0.16.7: the home-server library is **saved on the phone**. If the server can't be reached or the connection drops mid-load, AudioVerse keeps showing your saved library instead of an empty one, and each page of the download is retried up to 3 times. The saved copy holds titles and item IDs only, in app-private storage, and is deleted on Sign out. Your sign-in and addresses were already saved (encrypted); nothing needs re-entering after a failed load: tap Reload library.

### v0.16.6-alpha

v0.16.6: **Books → Select** (or long-press a cover): pick many books, then **Shelves…** to add or remove them from shelves in one go (or create a shelf and add them), plus bulk ★ Favorite and Mark finished. **Video:** the picker also offers MKV files labelled as Matroska, and if the phone can't decode a file's audio (DTS, TrueHD, some AC-3) or video, AudioVerse says so and suggests Emby or VLC instead of playing silently.

### v0.16.5-alpha

v0.16.5: **Tablo ↗** in the TV tab opens the official Tablo TV app (4th gen, package com.nuvyyo.TabloFAST), on phones and on Google TV / Onn, or its Play Store page if it isn't installed. AudioVerse stores no Tablo login. Tablo channels inside AudioVerse come through Home TV · Emby (Tablo2Plex on the Mac Mini). Council ruling U14, 2026-11-30.

### v0.16.4-alpha

v0.16.4: asks for Android's **local network** permission (Nearby devices) when you connect to a home server address, so newer Android versions let AudioVerse reach Emby / Jellyfin and antenna TV on your Wi-Fi. "Emby / Jellyfin login" label.

### v0.16.3-alpha

v0.16.3: the **Home TV · Emby** chip is always shown in TV. Until AudioVerse is signed in to the server (Library → Server) it explains how; after signing in it picks the change up when you return to TV.

### v0.16.2-alpha

v0.16.2: **Home TV · Emby** in the TV tab: live antenna channels from the home server (HDHomeRun today; a 4th-gen Tablo once Tablo2Plex is added to Emby). Appears when AudioVerse is signed in to the server. The server transcodes to H.264/AAC HLS (antenna MPEG-2 doesn't play on most phones); the login travels only as a header (any api_key in server URLs is stripped); the tuner is released when you change channel or press ✕.

### v0.16.1-alpha

v0.16.1: easier channel surfing in **TV**. While a channel plays, the header folds into one line ("Lists ▾") so the channel list gets the room, the list scrolls to the playing channel, and a **Recent** row jumps back to your last channels. Buttons: ◀ CH / CH ▶ / ⛶ full screen. **Full screen:** swipe up or down to change channel, tap for the channel bar, **☰ Channels** opens the list beside the picture without leaving full screen; Back closes it, then leaves full screen.

### v0.16.0-alpha

v0.16: **Books** tab, an iBooks-style **Bookshelf** for your own EPUB and PDF files. Pick folders (phone, SD, USB); covers, titles and authors are read on the phone. Cover grid with Continue reading, filters (EPUB, PDF · Magazines, Favorites, Finished), and groups by Folder, Author or your own Shelves. **PDF reader**, magazine style: swipe or tap the edges to turn, two-page spreads in landscape, pinch or double-tap to zoom. **EPUB reader**, book style: sideways page turns, contents, font size, Light / Sepia / Dark. Your place is saved in every book. Book scripts are removed and the reader never goes online.

### v0.15.1-alpha

v0.15.1: DJ browser adds **Artists** and **Folders** (open one, then load a song or Queue all → A / B). Each deck has a **queue** (+Q on any song; reorder, shuffle, clear) and the booth has **AUTOPILOT**: near the end of each song the other deck starts its next queued track at hot cue 1, tempo-matched when both BPMs are known, and blends over the fade time; the deck that finished loads its next song. Queues alternate, and one queue alone still feeds both decks.

### v0.15.0-alpha

v0.15: **Studio** tab, a one-person podcast desk. Mic (phone, or a USB mic / interface when plugged in) through voice processing: rumble filter, noise gate, compressor, warmth and presence, limiter, with presets Natural / Broadcast / Radio voice. A music bed from your phone songs that ducks under your voice, 8 sound pads (built-in, or your own clips up to 30 s, loaded from a file or recorded from the mic), channel faders with meters and mutes, EAR (hear yourself, headphones only), and REC: the whole mix to an .m4a in Recordings/AudioVerse Studio. **Ask Claude: what song is this?** on Now Playing, Radio and Studio: names what AudioVerse is playing (tags or the station's title) or hands off to Shazam / Google for music around you, then opens Claude with the question typed in for you to send. Transmission TV now starts with ★ My Favorites (157 picks, v0.14.3).

### v0.14.2-alpha

v0.14: **DJ Pro**, a landscape, VirtualDJ-style layout. Scrolling waveforms for both decks (bass in blue, beat grid, cue and loop markers); Deck A | Mixer | Deck B. Each deck: BPM detected on the phone, vinyl jog platter (VINYL on: grab the record to scratch forward and back or rewind, let go to carry on; VINYL off: scrub / bend), tempo fader ±8 %, SYNC (tempo up to ±16 % incl. double / half time, then beat alignment), CUE / PLAY, 8 hot cues saved per track, loop IN / OUT and 1-2-4-8 beat loops. Mixer: GAIN, HIGH / MID / LOW (kill to −26 dB), FILTER (low-pass left, high-pass right), ECHO (dotted 1/8 at the deck's tempo), channel faders with meters, crossfader with curves and timed fades. Browser (songs, playlists, radio, search, load to A or B) and an 8-pad sampler slide up from the bottom. Waveforms and BPM cover phone, USB and SD files; streams and home-server tracks play without them.

### v0.13.0-alpha

v0.13: **Transmission TV**, AudioVerse's own curated TV lineup, built on the device from public lists in eight groups: Philadelphia, News (CNN Headlines, NBC News NOW, TYT Network, …), Hip-Hop Videos, R&B / Soul Videos, Gospel, African American, Caribbean, Africa. First among the free lists (opt-in) and the default when you have no playlist of your own. It refreshes every 12 h; Reload rebuilds it. The same lineup is in the browser edition, and `docs/build_diaspora_m3u.py` builds it on the Mac Mini for Emby Live TV.

### v0.12.0-alpha

v0.12 (Council Phase 1): stricter home-server http rule (VPN or Trusted home Wi-Fi), Emby-compatible sign-in, auto Data saver on mobile data, free TV lists opt-in, browser edition without "Remember", Cloudflare static-site config, public APK publishing held until verified (repo variable `PUBLISH_APK=true`).

### Earlier versions: v0.8.0-alpha (free TV lists, Onn / Google TV, browser edition in `web/`); v0.7.0 added USB drives, M3U lists, default player; v0.6.0 added DJ; v0.5.0 added IPTV; v0.4.0-alpha — AudioVerse + Transmission Across the Diaspora

One app for the phone's music and live radio, plus video:

| Tab | What it does |
|-----|--------------|
| **Library** | Categories: Songs · Artists · Albums · Playlists. Playlists mix phone songs and live stations; Favorites is built in. `+` adds anything to a playlist; ↑ ↓ ✕ reorder and remove inside a playlist. |
| **Library → Rescan / Folders** | v0.7: **Rescan** rereads the phone library and your folders. **Folders → + Add folder** picks a folder on the phone, SD card or a USB drive (e.g. Samsung T5) with the system picker; AudioVerse finds MP3, FLAC, Opus, M4A, WAV, AIFF… and videos in it (subfolders included). It rescans automatically when a drive is plugged in or the phone's media index changes. Unplugged drives show "Not connected". Songs also on the phone's index aren't listed twice. Folder videos appear in Video → Watch. |
| **Open with AudioVerse** | v0.7: AudioVerse appears in "Open with" for music (MP3, FLAC, Opus, M4A…), video (MP4, MKV, WebM…) and M3U files. Pick **Always** to make it the default player. Music plays right away, videos open in Watch, M3U files go to Video → TV after you confirm. Share text with IPTV links to AudioVerse to import them. |
| **Radio** | The Transmission catalog (`app/src/main/assets/stations.json`, 166 entries, 75 live streams). Category chips (Featured, Philly, Hip-Hop, R&B, Gospel, Jazz, Talk, HBCU, Afrobeats, Amapiano, Reggae, UK, Podcasts, SiriusXM…), search and Shuffle. Live streams play in the AudioVerse engine, so the EQ, limiter, lock screen and Buds controls apply; next / previous move to the next station. Song titles from the stream (ICY) show in the app and on the lock screen. Podcasts, SiriusXM and other platforms open in their own app. |
| **Playing** | Now playing. Live stations show LIVE and the current song title instead of a seek bar. ♥ Favorite and + Playlist. |
| **EQ presets** | v0.11: Sound → **Presets**: Flat, Boom Bap, Bass Boost, R&B Warm, Vocal, Bright, Late Night, Earbuds. One tap sets the curve and a matching preamp (minus the biggest boost) so it doesn't just hit the limiter. **Save mine** stores up to 8 of your own. |
| **Search** | v0.11: Library search box (song, artist, album or folder) works in every category, plus a new **Folders** category. **Search** on Now Playing finds anything in the library and plays the results in order. |
| **Home server** | v0.10: Library → **Server** signs in to Jellyfin on the Mac Mini. Its songs join the Library (and DJ, playlists); its videos appear in Watch. Home / VPN address first (Wi-Fi or Tailscale/Meshnet), Cloudflare Tunnel + Access as backup. **Data saver** asks the server for MP3 192k / 4 Mbps video. Setup: `docs/HOME-SERVER.md`. |
| **Video folders & playlists** | v0.9: Video → Watch → **+ Add video folder** (phone, SD or USB drive). Tapping a folder video plays on through the rest. **+** on any video adds it to a video playlist; playlists play all, reorder (↑ ↓), remove (✕); **Up next** with ◀ ▶ while a list plays. |
| **Free TV lists** | v0.8: six no-login playlists built into Video → TV (IPTV-Org US / by category / worldwide, Free-TV, Pluto TV US, Samsung TV Plus US). Unofficial, community-run; some channels will be offline. Adult groups (XXX) hidden unless you tap Show. |
| **Onn / Google TV** | v0.8: the same APK installs on Android TV / Google TV boxes (Onn 4K, Onn 4K Pro), appears on the TV home screen with a banner, and works with the remote's D-pad and play/pause. Touch-only bits (the control wheel) aren't needed on TV. |
| **TV imports** | v0.7: in Video → TV → Add, **Paste a list** takes M3U text or one link per line ("Name, link" allowed): provider playlist links (get.php, .m3u) are saved one by one, single stream links become one channel list. **Pick file** also takes a .txt of links. |
| **DJ** | v0.6: two decks (A / B) and a crossfader. Load phone songs (MP3, FLAC, lossless), playlist entries or live stations on either deck. Play, Cue, ±5 s nudge, tempo ±8 % with pitch kept, per-deck level. Crossfader with centre detent and three curves (Smooth blend, Linear, Scratch cut); Fade to A / Fade to B blends automatically over 4–32 s and stops the deck that faded out. Each deck runs its own copy of your Sound settings (ReplayGain levels the two songs) with a lowered limiter ceiling so the mix can't clip. Screen stays on while a deck plays. |
| **Video** | **Watch**: Music TV channels (YouTube no-cookie embed of each channel's uploads, full screen supported) and a player for any video you pick from the phone. **Edit**: the existing cut editor (Mark start / End, export segments to Movies/AudioVerse). "Cut it ›" moves from Watch to Edit at the same spot. |
| **Video → TV** | IPTV (v0.5): paste your provider's M3U link (or pick an .m3u file). Channels load by group with search; tap to watch, ◀ ▶ to change channel, full screen supported. HLS and MPEG-TS streams; links without an extension are tried as TS, then HLS. Several playlists can be saved and switched with the chips. |
| **Sound** | DSP settings. **Engine tests ›** at the top opens the Phase 1 gate screen. |

To update the station list, edit `stations.json` (same fields as the Transmission HTML: name, city, tags, cat, type, url, ytChannel).

## Phase 1 engine gate (v0.1.0-gate)

A single-screen test app that answers the Phase 1 questions on real hardware:

| # | Test | Passes when |
|---|------|-------------|
| 1 | Gapless playback | Longest digital silence at the track change is under 5 ms (provisional) and there's no audible gap |
| 2 | 24-bit / float through DSP | The DSP chain receives 32-bit float at the file's own sample rate |
| 3 | Jellyfin + Cloudflare Access | Header-only login works, a seek uses an HTTP 206 range request, there's no token in any URL, and credentials only go over HTTPS |
| 4 | Radio now-playing (ICY) | A stream title arrives within 30 s |
| 5 | Bit-perfect USB query | The phone reports at least one bit-perfect format for the attached DAC (query only) |
| 6 | Screen-locked playback | Audio keeps playing for 60 s with the screen locked (you report the result) |

Run tests 1 and 2 with **Float output** both ON and OFF. That shows whether Media3 runs custom audio processors on hi-res float audio. If it doesn't, the DSP needs a custom audio sink.

"Copy results" puts a text report on the clipboard for the AiVerse Council. It contains no URLs, hostnames or tokens.

## Get the APK

1. Push to `main` (or Actions → Android build → Run workflow).
2. Open the finished run → Artifacts → `audioverse-gate-debug-apk`.
3. On the phone, allow installs from your browser or file manager, then open the APK.

**Stable signing (recommended):** without it, each build is signed with a new throwaway key, and you have to uninstall before installing the next build. To fix that, create a debug keystore once and add it as the repository secret `DEBUG_KEYSTORE_BASE64`:

```bash
keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey \
  -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
base64 -i debug.keystore | pbcopy   # macOS; then paste into GitHub → Settings → Secrets → Actions
```

Don't commit the keystore. `.gitignore` blocks it.

## Layout

```
app/            Phase 1 gate app (Compose), PlaybackService (MediaSession)
core/dsp/       DSP chain: ReplayGain, preamp, vocal stage, 10-band EQ, channel mixer, limiter (+ unit tests)
core/network/   Header-only auth interceptor, Keystore credential store, privacy-safe HTTP recorder
core/playback/  PlaybackBackend interface + Media3Backend
```

## Versions

AGP 8.7.3 · Kotlin 2.0.21 · Media3 1.5.1 · compileSdk 35 · minSdk 29. These are known-good versions picked for the first green build. Bump them once CI passes.

- **0.19.0:** Library → Files: gallery of the phone's photos, videos and audio (MediaStore; READ_MEDIA_IMAGES/VIDEO/AUDIO, "limited access" supported), fast thumbnails, full-screen swipe preview (pinch/double-tap zoom, inline video), Info/Share/Open with/Watch Pro, categories (Images, Videos, Audio, Downloads, New 7 days, Largest, Recycle Bin), search + sort, phone storage breakdown, multi-select, Android Recycle Bin (30-day trash, restore, delete forever — all via the system's confirmation dialog).
- **0.18.0:** Radio Plus + Watch Pro (native). Radio: Discover worldwide (Radio Browser search by station/call sign, country, genre; mirror fallback; adult and login-bearing links filtered), My stations (add by stream link), recorder (saves the station's own MP3/AAC/Ogg bytes to Music/AudioVerse Recordings; keeps going with the screen off while playing; 3 h / 200 MB caps; not HLS), sleep timer (15/30/60/90 min, monotonic clock). Watch: speed menu 0.25–3×, ±10 s, external subtitles (SRT/VTT/ASS), resume where you left off (last 100 videos), play a video link (MP4/MKV/WebM/HLS). Radio alarm comes in a later build.
- **0.17.1:** TV "Apps ▾" menu opens Tablo, Netflix, Hulu, Disney+ and Starz in their own apps (Play Store if not installed); stops a playing Home TV channel first to free the tuner. Launch only, nothing is shared.
- **0.17.0:** TV favorites: tap ☆ on any channel (Home TV, Gamma, playlists); a ★ Favorites chip comes first and channel surfing stays inside it. Saved encrypted on the phone, keyed by channel id / name, never by stream link.
- **0.16.9:** Home TV loads every Live TV channel (pages through thousands of antenna + IPTV channels); before, a 2,000-channel cap hid channels such as NBC 10.1 once Gamma was added.
