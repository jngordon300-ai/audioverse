// Builds web/AudioVerse.html: one self-contained file (no CDN, no server).
// Usage: node web/build.mjs <hls.light.min.js> <mpegts.js>
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const [hlsPath, mpegtsPath, pdfjsDir] = process.argv.slice(2);
if (!hlsPath || !mpegtsPath || !pdfjsDir) { console.error("usage: node build.mjs <hls.light.min.js> <mpegts.js> <pdfjs-dist/build dir>"); process.exit(1); }
// pdf.js goes in a text/plain block and is imported from a blob: it must not contain these sequences.
const raw = f => { const c = readFileSync(join(pdfjsDir, f), "utf8"); if (/<\/script|<!--|<script/i.test(c)) throw new Error(f + " has HTML-breaking text"); return c; };

// Inline scripts must not contain a closing script tag.
const safe = code => code.replace(/<\/script/gi, "<\\/script").replace(/<!--/g, "<\\!--");
const stations = JSON.parse(readFileSync(join(here, "../audioverse/app/src/main/assets/stations.json"), "utf8"));
const lib = (path, name) => `/* ${name} — Apache License 2.0 (bundled, unmodified) */\n` + safe(readFileSync(path, "utf8"));

let html = readFileSync(join(here, "app.html"), "utf8");
html = html.replace("/*__HLS__*/", () => lib(hlsPath, "hls.js 1.5.20 light, © Dailymotion"))
           .replace("/*__MPEGTS__*/", () => lib(mpegtsPath, "mpegts.js 1.7.3, © xqq / bilibili"))
           .replace("/*__STATIONS__*/", () => safe(JSON.stringify(stations)))
           .replace("/*__TVFAVS__*/[]", () => safe(JSON.stringify(readFileSync(join(here, "../audioverse/app/src/main/assets/tv_favorites.txt"), "utf8")
             .split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith("#")))))
           .replace("/*__DJPRO__*/", () => safe(readFileSync(join(here, "dj-pro.js"), "utf8")))
           .replace("/*__BOOKS__*/", () => safe(readFileSync(join(here, "books.js"), "utf8")))
           .replace("/*__RINGSIDE__*/", () => safe(readFileSync(join(here, "matches.js"), "utf8") + "\n" + readFileSync(join(here, "ringside.js"), "utf8")))
           .replace("/*__PDFJS__*/", () => raw("pdf.min.mjs"))
           .replace("/*__PDFJSWORKER__*/", () => raw("pdf.worker.min.mjs"));
if (/\/\*__(DJPRO|TVFAVS|BOOKS|RINGSIDE|PDFJS|PDFJSWORKER)__\*\//.test(html)) throw new Error("a module was not inlined");
writeFileSync(join(here, "AudioVerse.html"), html);
// Static site for Cloudflare Workers (wrangler.jsonc at the repo root serves web/public only).
mkdirSync(join(here, "public"), { recursive: true });
writeFileSync(join(here, "public", "index.html"), html);
console.log("wrote web/AudioVerse.html", (html.length / 1024).toFixed(0), "KB");
