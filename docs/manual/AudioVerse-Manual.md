---
title: AudioVerse Manual
version: 0.26.0-alpha
date: 2026-12-27
---

# Welcome to AudioVerse

AudioVerse is one app for your music, world radio, live TV, video, a two-deck DJ, a recording studio and your books. This manual ships inside the app and is replaced with the newest edition every time you update, so it always matches the version you have.

Every tab has a quick card of its own: it appears the first time you open the tab after an update, and you can bring it back any time by tapping the tab you're already on at the bottom of the screen.

## What's new

### 0.26.0

- Ringside › Matches: connect the videos you already have to the people in your catalog. AudioVerse suggests names it finds in your file names; you confirm each one.
- Each person's page lists the matches you have, with Play all.
- Add other ring names to a person, and matches filed under those names are found too.
- Bookmarks: tap + Bookmark while a match plays, name it, and jump back to it any time.
- Resume shows on every match, along with Watched. AudioVerse now remembers the last 1,000 videos and forgets the oldest first; before, it could forget one you had just watched.
- Links and bookmarks follow a file by its name, so moving it to another drive or the home server keeps them.

### 0.25.0

- TV Mode: full-screen TV made for a remote, with an info banner, channel numbers and one guide for all your sources. It turns itself on on TV devices.
- Phone remote: use AudioVerse on your phone to control AudioVerse on your TV over your home network.
- Last channel goes only to channels that really played, across all sources, and survives a restart.
- Changing Home TV channels quickly no longer leaves tuners busy. Only the channel you stop on takes a tuner.
- Streams that drop reconnect by themselves twice, and there's a Try again button when a channel fails.

### 0.24.1

- Ringside: Undo last import no longer removes notes, favorites or links you added after the import.
- Ringside: export the complete database, your favorite people or your shortlisted footage. Import accepts all three, plus the People export from the old Ringside web page.
- Ringside: People, Footage and Shortlist each keep their own search, with a Clear filters button.

### 0.24.0

- Ringside, under Video: your private wrestling archive. Import your catalog once, then search people and matches offline, shortlist, take notes and link your own files.

### 0.23.3

- Builds are now signed with one permanent key, so future updates install over the old version and keep your settings. Installing 0.23.3 needs one last uninstall of the old version.
- Antenna · Tablo addresses are saved the moment you tap Save.

### 0.23.2

- YouTube links: in Video › Play a link they open in the YouTube app; in the browser edition they play in YouTube's own player.

### 0.23.1

- This manual now lives in Books, always up to date.
- Quick cards for every tab: tap the tab you're on to see its card again.

### 0.23.0

- Xtream Codes login for IPTV providers: categories and the provider's TV guide load on their own.
- Custom TV add-ons: paste an https:// or stremio:// link ending in /manifest.json.
- Channels with several feeds fall back to the next feed automatically.
- Check channels marks each channel working, offline or unsupported.
- TV guide lines ("Now · Next") for Xtream, and for any playlist or add-on you give a guide link.
- Export and import your add-on list between devices.

### 0.22.x

- Antenna · Tablo direct, with a 4-hour guide grid and remote-control keys.
- Antenna channels play through VLC's engine, so MPEG-2 and Dolby sound work on phones that can't decode them.
- A clear message and a one-tap Try Home TV · Emby button when an antenna channel can't play.
- New free lists: Tri-State (Pennsylvania, New Jersey), Diaspora (Africa, Caribbean), Sports, Music and News.

## Getting started

AudioVerse has eight tabs along the bottom: Library, Radio, Playing, DJ, Studio, Video, Books and Sound.

1. Install the APK. Until AudioVerse is on Google Play, open the .apk file on the phone and allow installs from that source when Android asks. Updating over an older version keeps your playlists, cues, stations, TV sources and favorites.
2. Allow access. The first time you open Library, tap Allow music access. Files asks separately for photos and videos.
3. Add folders on a USB drive (for example a Samsung T5) from Library › Folders so their music and video join the library.
4. Use the mini player at the bottom to open Playing, where the controls, queue and song ID live.

| Tab | What it's for |
|---|---|
| Library | Songs, Artists, Albums, Folders, Playlists, Files and Capture |
| Radio | TRANSMISSION stations, worldwide search (Discover), My Stations |
| Playing | Now playing, queue, song ID |
| DJ | Two decks, queues, autopilot, Mix Program and crates (turn the phone sideways) |
| Studio | Mic recording with a music bed and sound pads |
| Video | Watch Pro, the clip editor and TV (IPTV, Xtream, add-ons, Tablo, Home TV) |
| Books | EPUB and PDF reader, and this manual |
| Sound | 10-band EQ, presets, ReplayGain, mono |

## Library, Files and Capture

### Library

- Songs, Artists, Albums, Folders: tap to play; the rest of the list becomes the queue.
- Add folder: plug in the drive, tap Add folder and choose its Music (or any) folder. AudioVerse reads only the folders you pick.
- Playlists: long-press a song › Add to playlist, or create one from the Playlists tab.
- Search finds songs, artists, albums and folders as you type.

### Files

1. Open Library › Files and allow photo and video access.
2. Pick a category: All, Images, Videos, Audio, Downloads, Recent, Largest or Recycle bin. The bar at the top shows how full the phone is.
3. Tap any item for full-screen preview. Swipe for the next one; pinch or double-tap to zoom photos; videos play in place.
4. Long-press to select several, then Share, Recycle, Restore or Delete forever.

Recycled items stay in the bin for about 30 days. Delete forever cannot be undone, and Android asks you to confirm.

### Capture

Capture saves videos and playlists from YouTube, X, Reddit, OK.ru, Dailymotion, Rumble, Streamable and Vimeo, or just their audio, when you own them or have permission.

1. In the YouTube, X, Reddit or browser app, tap Share and choose AudioVerse. Capture opens with the link filled in, or paste a link yourself.
2. Choose Video (Best, 1080p, 720p or 480p) or Audio only (MP3, M4A, WAV or FLAC).
3. Tick the permission box and tap Add to capture queue. Progress shows in a notification, so you can lock the phone.
4. Videos save to Download › AudioVerse Capture; audio saves to Music › AudioVerse Capture and joins the Library.

If one site starts failing, tap Update engine. Spotify and streaming apps are copy-protected and can't be saved. Private or login-only posts fail because Capture never uses your logins. Up to 200 videos per playlist and 8 GB per file.

## Radio

Radio has three views: TRANSMISSION (the built-in station list), Discover (worldwide search) and My Stations.

- Discover: type a station name, or a two-letter country code (US, JM, NG) and a genre (jazz, gospel, talk).
- Save a station: tap the star on any result to add it to My Stations.
- Add your own: My Stations › Add › name and stream link. Links that contain a username or password are refused.
- Shuffle plays a random station from the current view.
- Record: while a station plays, tap Record, then Stop & save. Recordings go to Music › AudioVerse Recordings and stop on their own at 3 hours or 200 MB. For personal listening only.
- Sleep timer: 15, 30, 60 or 90 minutes; tap ✕ to cancel.

Black and progressive talk stations to try in Discover: WURD, WVON, WOL, WCPT 820 and Progressive Voices.

## DJ

Turn the phone sideways. Deck A is on the left, Deck B on the right, and the crossfader sits between them.

| Control | What it does |
|---|---|
| Platter | Drag to nudge the beat. With VINYL on, touch grabs the record |
| Waveform | Colored lines are hot cues, green is MIX IN, red is MIX OUT |
| Hot cues 1–8 | Tap an empty pad to set a cue; tap a set pad to jump there |
| LOOP / IN / OUT | Set a loop start and end; LOOP turns it on or off |
| SYNC | Matches this deck's tempo to the other deck |
| GAIN, HIGH, MID, LOW | Volume trim and 3-band EQ |
| FILTER, ECHO | Low-pass / high-pass filter and echo |

### Queues, AUTOPILOT and MIX PROGRAM

- BROWSER (or LOAD on a deck) searches your music. LOAD puts a song on a deck; +Q A / +Q B adds it to that deck's queue.
- ◀ / ▶ run an automatic crossfade; the fade button switches between 4, 8, 16 and 32 seconds.
- AUTOPILOT mixes into the other deck near the end of each song and loads the next song from that deck's queue.
- MIX IN (green) is where a song starts when mixed in; MIX OUT (red) is where a playing song hands over. Tap ⏱ to type exact times such as 3:42.5.
- MIX PROG: when the playing song reaches its MIX OUT, the other deck jumps to its MIX IN, syncs and crossfades.

### Crates

A crate is a song list you can carry between the phone and the browser edition: titles, artists, A/B tags and mix points, never the audio.

- Export: name the crate and tap SAVE .JSON, .M3U8 or SHARE LIST.
- Import: OPEN FILE… (a crate, an .m3u or a playlist CSV), or paste "Artist - Title" lines and tap MATCH PASTED.
- Songs you don't have show ✗; COPY MISSING copies the list.

## Studio

Podcast-style recording: your mic over a music bed, with 10–20 second sound pads. Recordings save to the phone.

## Video: Watch and Edit

### Watching

- Play a video from your phone or a video link (direct MP4, WebM or HLS). YouTube links open in the YouTube app.
- Speed 0.25× to 3×, −10s / +10s, and resume where you left off (the last 100 videos).
- Subtitles: tap Subtitles and pick an SRT, VTT or SSA file.
- Full goes full screen; turn the phone sideways for landscape.

### Cutting a video into clips

1. Tap Cut › while watching, or open a video in Edit.
2. Play to where a clip starts and tap Mark start; play to its end and tap End.
3. Rename segments (for example "Match 1") and tap Export. The original is never changed.

### Ringside

A research archive of wrestlers and match leads. It opens empty: the catalog is your own file and never ships with AudioVerse.

1. Tap Video › Ringside › Import ringside.json and pick your file. You see what will change before anything is saved.
2. People: search by name, alias or ID. Accents and capitals don't matter. Open a person for their source and for YouTube, Dailymotion and Rumble searches.
3. Footage: match leads with show, date as listed, coverage and an estimated size. Tap + to shortlist.
4. In a video lead, tap + My file to link a video from your folders or home server, and Confirm who's in it to connect people.

**Matches: your own videos**

1. Add your wrestling folder in Watch, or connect your home server in Library.
2. Tap Ringside › Matches › To review. It lists everyone named in your file names. Open a person, check the ticks, and tap Link.
3. Open a match to play it, resume it, see who's in it, or add someone.
4. While it plays, tap + Bookmark. Tap a bookmark to jump to it. Ringside › takes you back to the match.
5. On a person's page, + Another ring name finds matches filed under a different name.

- A name is only ever a suggestion. A one-word name says "check", because it may be someone else. The channel in brackets at the end of a download is ignored.
- Not in it takes a match off that person's list for good. You can still add them by hand.
- Links and bookmarks are kept by file name. Rename a file and they stay with the old name.
- AudioVerse never moves, renames or copies your videos.
- To carry your links and bookmarks to another device, export the complete database there and import it. Resume points stay on each device.

- Links open outside AudioVerse. Ringside never downloads anything.
- Importing again updates the catalog and keeps your favorites, shortlist, notes and links. Undo last import takes back what the import brought and keeps anything you added since.
- Import also accepts the People and Footage exports from the old Ringside web page. People are added or updated, ticked matches join your shortlist, and nothing is cleared.
- Export offers the complete database, selected people (your favorites) or selected footage (your shortlist). Each file includes your notes on what's in it. Treat it as private.

## TV

TV brings together every kind of channel source. Pick a source from the chips at the top, search or filter by category, tap ☆ for favorites and use CH ◀ / CH ▶ to flip. Recent shows what you watched last.

| Source | What it is | How to add it |
|---|---|---|
| Transmission TV | Built-in free channels | Always there |
| Free lists | Public lists (US, Tri-State, Diaspora, Sports, Music, News, Worldwide) | Turn on free lists |
| M3U playlist | Your provider's or a public .m3u link, a file, or pasted text | + Add › M3U link / file |
| Xtream login | Your IPTV provider's server, username and password | + Add › Xtream login |
| Add-on | A TV add-on link ending in /manifest.json | + Add › Add-on |
| Antenna · Tablo | Your Tablo's antenna and streaming channels, via Tablo2Plex on the Mac | Address › the Mac's 192.168… or 100.… address |
| Home TV | Live TV and recordings from your Emby or Jellyfin server | Home server screen |

### TV Mode

Full-screen TV for a remote control. On an Android TV, Google TV (Onn) or Fire TV device it opens by itself. Anywhere else, tap TV › TV Mode › Open TV Mode now. The same screen has the setting: Automatic, Always on, or Off.

| Button | Watching | Info banner | Guide |
|---|---|---|---|
| ▲ ▼ | Change channel | Change channel | Move up and down |
| ◀ | Last channel | Last channel | Earlier programme |
| ▶ | Info banner | Favorite | Later programme |
| OK | Info banner | Guide | Watch |
| Back | Leave TV Mode | Close | Close |
| CH+ CH− | Change channel | Change channel | Jump a page |
| Numbers | Tune a channel | Tune a channel | Find a channel |

- Everything works with only the arrows, OK and Back. Guide, Info, Last and Play buttons work too if your remote has them.
- Numbers: type 3.1, or 31 if your remote has no dot. 3 alone goes to the first channel starting 3. Wait two seconds or press OK. Channels with no number use their place in the list.
- Moving around the guide never changes the channel or takes a tuner.
- The guide shows your favorites first, then Home TV, Antenna · Tablo and your own lists. Press ▲ at the top row to pick one source, or to reach the settings. With all sources showing, each list is cut to 300 channels.
- Add-ons and free lists appear only while they're the open list.
- On a touch screen: swipe up or down for the channel, tap for the banner, tap a programme twice to watch.

### Phone remote

Your phone can control AudioVerse on your TV while both are on the same home network.

1. On the TV, in the guide: press ▲ at the top row, move to ⚙ TV Mode & phone remote and press OK. Turn on Let a phone control this device, then choose Pair a phone.
2. On the phone: Video › TV › TV Mode › Control a TV. Pick the TV, or enter the address it shows, and type the 8-character code.
3. The phone shows what's on and has arrows, numbers, Guide, Info, Last, favorites and volume.

- It's off until you turn it on, and the TV listens only while AudioVerse is on its screen.
- A code works once and lasts 3 minutes. Five wrong codes end pairing. Remove a phone at any time on the TV.
- Everything is encrypted. Only button presses and channel and programme names are sent: never a stream link or login.
- It refuses VPN, Tailscale and internet addresses.
- It controls AudioVerse only. It can't switch the TV on or run other apps, and volume changes the TV box, which some TVs ignore.

### Xtream login

1. TV › + Add › Xtream login.
2. Enter the server (for example http://provider.example:8080), username and password.
3. Tap Test connection: you'll see the account status, expiry date and connections in use. Then Save.

Channels load in the provider's categories, and the provider's guide fills in "Now · Next" on each channel. A pasted provider link with get.php in it is recognised and saved as an Xtream login automatically.

The login is stored encrypted on the phone and sent only to that provider. If the server address starts with http://, your username and password travel unencrypted every time you change channel: prefer the provider's https address, and home Wi-Fi.

### Custom add-ons

1. TV › + Add › Add-on.
2. Paste a link ending in /manifest.json. Both https:// and stremio:// links work; plain http:// is refused.
3. Tap Add add-on. AudioVerse checks the add-on first and tells you if it needs setting up on its own website, or has no TV channels.

AudioVerse includes no add-ons. An add-on's publisher chooses its channels, sees which ones you open and is responsible for having the rights to them: add only ones you trust. Feeds that point at your home network are blocked. Torrent, YouTube and website-only feeds can't play, and the app tells you when that's all a channel offers.

- Refresh reloads the add-on's channels.
- Export shares your add-on links (never your M3U links or Xtream logins) to move them to another device: paste the export into + Add › M3U link / file › Paste a list. A configured add-on's link can contain your account key for that add-on, so send it only to yourself.

### Feeds and automatic fallback

When a channel has more than one feed (an add-on's alternatives, or an Xtream channel's HLS and MPEG-TS versions), AudioVerse plays the first. If it errors, or shows no picture within 20 seconds, the next one starts by itself. The line under the player shows "Feed 2 of 3".

When nothing works, the message says why: refused (HTTP 403), not found, server unreachable, copy-protected, or this device can't decode it.

### Check channels

Tap Check channels to test up to 300 of the channels on screen, eight at a time. Each gets a dot: green working, red offline, grey no playable stream. Stop check ends it early.

### TV guide

- Xtream logins load their guide automatically.
- For an M3U list or add-on, tap Guide link and paste an XMLTV link (.xml or .xml.gz) whose channel IDs match the list's tvg-id tags.
- Each channel row shows "Now: … · Next 9:00 PM …"; Reload refreshes the guide.

### Antenna · Tablo direct

Antenna TV straight from Tablo2Plex on the Mac, with no Emby in between.

1. Pick Antenna · Tablo, tap Address and enter the Mac's home (192.168…) and Tailscale (100.…) addresses with port 8181, one per line. Internet addresses are refused because Tablo2Plex has no password.
2. The Guide shows 4 hours across, with a now-line. Tap a show once to read about it; tap again, or ▶ Watch, to tune.
3. On a Shield or Onn remote: ▲▼ channel, ◀▶ program, OK watch, CH+/CH− surf, Last-channel to go back.

Antenna channels play through VLC's engine, which decodes MPEG-2 video and Dolby sound on any phone. If a channel is still tuning after 15 seconds (all 4 tuners may be busy), you'll get a message and a Try Home TV · Emby button.

### Home TV (Emby or Jellyfin)

1. Open the Home server screen and fill one or both addresses: Home / VPN (for example http://100.x.x.x:8096 over Tailscale) and Cloudflare (https://media.yourdomain.com).
2. Enter your server username and password, and the service token if the Cloudflare address is behind Cloudflare Access.
3. Tap Connect. Movies, music and Live TV load.

Data saver lowers quality on mobile data. Sign out removes the saved login.

## Books

Books reads EPUB books and PDF magazines from folders you pick.

- + Add picks a folder (Downloads, Documents, an SD card or a USB drive). AudioVerse sees only those folders.
- Filter by EPUB, PDF, favorites or finished; group by folder, author or shelf.
- Select lets you favorite, shelve or finish several at once.
- This manual is always in Books, under Built in, and is replaced with the newest edition after each update.

## Sound

| Setting | What it does |
|---|---|
| 10-band EQ | 31 Hz to 16 kHz; presets, Save mine, Flat to reset |
| ReplayGain | Off, Track or Album, to even out loudness |
| Mono | Mixes left and right to both ears |
| Engine tests | Checks the audio engine if playback sounds wrong |

## Privacy and security

- No account, ads or analytics. Your library, playlists, cues, mix points, stations, TV sources and favorites stay on the phone.
- Passwords (home server, Xtream) and add-on links are stored encrypted on the phone and never shown, logged or included in exports.
- Stream links that contain a username or password are refused for stations and shared lists.
- Third-party add-ons and free lists can't reach devices on your home network.
- Crates hold song names, A/B tags and mix times only.
- What leaves the phone: radio searches to the public Radio Browser directory, and the streams, playlists, logins and add-ons you choose to use.
- You are responsible for having the right to play, record and share what you use.

## Troubleshooting

| Problem | Fix |
|---|---|
| Library is empty | Library › Allow music access; for a USB drive, Add folder again |
| Home server not reachable | The Mac must be awake with Emby running; on mobile data, connect Tailscale |
| Antenna channel stuck tuning | Start Tablo2Plex on the Mac; all 4 tuners may be busy; try Home TV · Emby |
| Xtream: wrong username or password | Retype them; check the server address and port with your provider |
| Add-on: needs setting up | Configure it on the add-on's own website and paste the link it gives you |
| Channel says only torrent / YouTube links | That channel has no direct feed; try another source |
| Many channels offline | Tap Check channels; free lists change often |
| A radio station won't play | Search it again in Discover; small stations change links often |
| MIX PROGRAM didn't fire | The other deck needs a song (or AUTOPILOT), and the playing song a MIX OUT |
| Install blocked | Allow installs from this source; a version signed differently must be uninstalled first |
