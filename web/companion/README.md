# AudioVerse local FFmpeg companion (optional, Mac only)

Council build (ChatGPT, v0.20.4) reviewed and hardened by Claude (anti-framing headers added).

- Binds to 127.0.0.1 only; checks Host, Origin and a random per-run token; fixed FFmpeg presets; no shell;
  file/pipe protocols only; uploaded copy only (originals untouched); 4 GiB cap; one job at a time; scratch deleted on exit.
- Run: put the AudioVerse HTML beside this file named `AudioVerse-v0.20.4-File-Explorer.html`, then
  `python3 audioverse_local.py --port 8765` (needs `brew install ffmpeg`). Ctrl-C stops it.
- Never expose port 8765 through Cloudflare Tunnel, Tailscale Serve/Funnel or a router. Don't add it as a login item without review.
