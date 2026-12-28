# AudioVerse · Transmission — browser edition

`AudioVerse.html` is the whole app in one file, for the Mac Mini or a laptop. No install, no server, no account.

**Use it:** download `AudioVerse.html` and double-click it (Chrome or Edge recommended; Safari works except folder memory). Or host it on Cloudflare Pages.

| Tab | Notes |
|-----|-------|
| Library | **+ Add music folder** (your Music folder, an external drive). Chrome/Edge remember folders; click **Reconnect folders** on the next visit. Titles and artists come from file and folder names (Artist/Album/01 Title.flac or "Artist - Title"). Playlists and Favorites saved in this browser. |
| Radio | Same Transmission catalog as the phone app. |
| TV | **Home TV · Emby (v0.19):** sign in to your Emby or Jellyfin server and watch its Live TV (Tablo antenna through Tablo2Plex, Gamma through the Xtream Tuner plugin). Channels in number order, auto-retry and re-tune up to 3 times on a dropout, the tuner is released on ✕ / channel change / tab close, and the channel list is saved when "Remember" is ticked (token only, never the password). Works from the downloaded file at home (http://192.168.86.193:8096) or from AudioVerse on your own domain (see `home-proxy/`). The six free lists built in, plus your own link / pasted list / .m3u file. HLS and MPEG-TS via bundled hls.js and mpegts.js. Adult groups hidden unless shown. |
| DJ | **DJ Pro (v0.14)**, same layout as the app: scrolling waveforms with beat grid, BPM found in the browser, SYNC (tempo + beats), vinyl platter (drag to scratch / rewind; VINYL off = scrub / bend; mouse wheel nudges), tempo ±8 % (pitch moves with tempo, like vinyl), 8 hot cues saved per song, IN/OUT and 1-2-4-8 beat loops, GAIN / HIGH / MID / LOW / FILTER / ECHO, channel faders with meters, master limiter, crossfader with curves and timed fades, browser with Load A / B, 8-pad sampler. Live stations play on a deck without waveform, EQ or FX. |
| Watch | Music TV (YouTube no-cookie), videos from your folders or any video file. |

**Browser limits (the Android app has none of these):**
- Provider IPTV links (e.g. Gamma) usually don't send CORS headers, so a browser can't load them. Download the .m3u and use **Open file**, but the streams themselves may still be blocked; use the phone or Onn app for those.
- When hosted on https, plain-http streams are blocked (mixed content). Opening the file locally avoids that.
- No song titles from radio streams (ICY). The main player has no EQ; the DJ decks do.
- DJ decks decode the whole song into memory (songs up to 12 min, roughly 50–120 MB each). Hosted on https the decks run on the audio thread; opened as a local file they use a slower fallback.

**Privacy:** scripts are all inside the file (Content-Security-Policy blocks any other script source). Nothing is uploaded. Saved in this browser: playlists, settings, folder permissions, and an IPTV link only if you tick "Remember" (unencrypted — leave it off for links with a login; then it lasts for the session only).

**Rebuild:** (`app.html` + `dj-pro.js` → one file) `node web/build.mjs <hls.light.min.js> <mpegts.js>` (from npm `hls.js@1.5.20`, `mpegts.js@1.7.3`, Apache-2.0) after editing `app.html` or the station list.

**Home TV on your own domain (optional, `home-proxy/`):** a second Worker, `audioverse-home`, serves this same page on `audioverse.jaygordonai.com` and forwards `/emby/*` to the Mac through the existing tunnel. The tunnel's service token is a Worker secret (never in the browser), and `/emby/*` only answers requests with a valid Cloudflare Access login for that hostname (signature, audience, issuer and expiry checked); unconfigured = 503. The original static `audioverse` Worker is unchanged.

**v0.20.2 — Radio Plus** (ported from the Council's v0.20.1 onto v0.19.3, so Home TV paging, Favorites and the Apps menu are kept): worldwide station search via the public Radio Browser directory (name/call sign, region, country, genre, language; mirror fallback; adult and credential-bearing links filtered), My stations (add by stream URL), radio recorder (direct MP3/AAC/Ogg byte capture where the broadcaster allows CORS, or Chrome tab-audio capture; 120 min / 100 MiB caps, session-only until downloaded), wake-to-radio alarm (once/daily, volume, 5-min snooze, fallback tone; tab must stay open) and sleep timer. Home TV wording now leads with Jellyfin and detects Jellyfin vs Emby.

**v0.20.3 — Watch Pro** (Council build on v0.20.2, merged as-is plus one fix): Video player / Edit & convert / Music TV tabs; drag-and-drop or open local files, play direct HTTP(S)/HLS links (no logins in links); speed 0.25–3×, ±10 s, fit/fill/crop, loop, fullscreen, picture-in-picture, Remote Playback/AirPlay picker, PNG snapshot, resume position per file; external SRT/VTT with delay; audio/subtitle track picker where the browser exposes tracks; trim in/out with preview and real-time browser clip export (WebM, ≤5 min). "Convert with local FFmpeg" stays disabled unless the page is opened through the optional Mac Mini companion (not included / not reviewed yet). Fix: SRT styling tags (<i>, <b>, <u>) now render as styling instead of showing as text; other tags and ASS {\…} codes are removed.

**v0.20.4 — File Explorer** (Council build on v0.20.3, merged with the subtitle fix kept): Files tab — pick files/folders or drop them, import the AudioVerse library; category tiles (images, videos, audio, documents, archives, APK, downloads, recent, bookmarks, largest) with counts/sizes, selected-storage analysis, search/sort/grid/list, lazy image + video thumbnails, image viewer (zoom/rotate/next, dimensions), video/audio preview, text preview (128 KiB), ZIP listing (no extraction), Open in Watch Pro / player / Bookshelf, download a copy. Read-only: nothing is deleted or uploaded; the index lasts for the session, bookmarks persist. Optional Mac FFmpeg companion in `companion/` (reviewed + hardened).

## v0.20.5 DJ Crates
- DJ → **CRATES**: export Queue A/B as an AudioVerse crate (`.avcrate.json`), `.m3u8`, plain text, or the phone share sheet.
- Import: AudioVerse crate, `.m3u/.m3u8`, Spotify playlist CSV (Exportify format), or pasted `Artist - Title` lines.
- Songs match against loaded music (feat./remaster tags ignored, accents folded); load All→A, All→B, or Split (uses the crate's deck tag, else alternates). Missing songs get Spotify search links and "Copy missing".
- Crates hold titles/artists only — no audio, file paths, or logins. Imports cap at 4 MB / 5,000 songs; all text is escaped before display.

## v0.20.6 Mix Program
- Each deck has **MIX IN** (where the song starts when it's mixed in; blank = beginning or hot cue 1) and **MIX OUT** (when the playing song reaches it, the crossfade starts). Tap to set at the playhead, tap near it again to clear, or ⏱ to type exact times (m:ss.s).
- **MIX PROGRAM** arms it: at Deck A's MIX OUT, Deck B seeks to its MIX IN, BPM-syncs (optional), and the fade-length crossfade runs. Works with AUTOPILOT (refills the emptied deck from its queue) or alone.
- Mix points are saved per song (green IN / red OUT markers on the waveforms) and travel inside crates (`mixIn` / `mixOut` in ms).

## v0.22.0 Antenna TV
- TV › **Antenna · Tablo**: channels + XMLTV guide (now / next) straight from Tablo2Plex (`:8181/lineup.json`, `/guide.xml`), no Emby.
- Private addresses only (8181 has no password). The hosted https site can't reach it (mixed content) — use AudioVerse.html opened on the Mac.
- Antenna channels are MPEG-2 + AC-3, which browsers can't decode: listed with the guide, played via Home TV or the Android app. Tablo streaming channels (H.264/AAC) play here.

## v0.26.0 Ringside matches
- Ringside › **Matches** connects videos in your folders to people in the catalog. Names in file names are suggestions you confirm; one-word names need checking and the channel in brackets is ignored.
- Bookmarks and resume in Watch, on each match page and in search. Links and bookmarks are kept by file name, so they survive a move and travel in the complete export (no addresses, no logins). Positions stay in this browser: the last 1,000, oldest dropped first.
- Logic is in `matches.js` (same rules as `Matches.kt`), built in ahead of `ringside.js`.

## v0.25.0 TV
- Type a channel number, Last (L), Info banner (I), Try again, and drops reconnect twice. The banner and number show in full screen, and changing channel no longer leaves full screen.
- Only the channel you stop on opens a stream or takes a Home TV tuner; a tuner that opens late is closed.
- TV Mode, the all-sources guide and the phone remote are Android only.

## v0.24.1 Ringside fixes
- Undo last import takes back only what the import brought. Notes, favorites, shortlist entries and links you added since then stay.
- Three exports: complete database, selected people (favorites), selected footage (shortlist). All three import back, and so does the standalone page's People export.
- Each tab keeps its own search and filters, with a Clear filters button.

## v0.24.0 Ringside
- **Ringside** tab: a private research archive (People, Footage, Shortlist). It opens empty: import your own `ringside.json`; it's checked, previewed and kept in this browser only. Undo last import, export with your notes.
- The catalog is never bundled in this page or committed to this repository. Source is in `ringside.js`; `AudioVerse.html` and `public/` were rebuilt with v0.26.0, approved by the Chair on Dec 27, 2026.
- Links open in a new tab; nothing downloads. Files linked in the Android app show by name but play there.
