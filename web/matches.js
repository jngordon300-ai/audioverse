// ---------------- Ringside matches (browser edition) ----------------
// Connects the videos you already have to the people in the catalog. Same rules as Matches.kt in the Android app:
// a name in a file name is only a suggestion, and links and bookmarks belong to the file's name, so they survive a
// move to another drive or device. Files are never moved, copied, renamed or uploaded.
const RSM = {
  ext: /\.(mp4|mkv|webm|mov|avi|m4v|ts|m2ts|mpg|mpeg|wmv|flv|3gp)$/i, copied: /\.(mp4|mkv|webm)-\d{4}-\d{2}-\d{2}T[\d.]+$/i,
  dated: /^(\d{4}-\d{2}-\d{2}) - (.+)$/, channel: /^(.*\S)\s*\[([^\[\]]+)]$/, apos: /['’‘`´ʼ]/g,
  join: /\b(vs|v|versus|and|with|w|ft|feat|featuring)\b\.?/g, bout: /\b(vs|v|versus|match|wrestling|championship)\b/, max: 300
};
const rsBase = n => String(n || "").trim().replace(RSM.ext, "");
/** The same file has the same key in every place: no extension, case, accents or odd spacing. */
const rsKey = n => rsFold(rsBase(n)).replace(/\s+/g, " ").slice(0, 300);
/** File names can't hold / : ? " or |, so downloads use look-alikes. Shown as the real characters. */
const rsPlain = s => s.replace(/[⧸｜：？＂￼＊]/g, c => ({ "⧸": "/", "｜": "|", "：": ":", "？": "?", "＂": '"', "￼": " ", "＊": "*" })[c]).replace(/\s+/g, " ").trim();
/** "2024-01-01 - Title [Channel]" → its parts. Brackets count as a channel only in that pattern. */
function rsParts(name){
  const b = rsBase(name).replace(RSM.copied, ""), d = b.match(RSM.dated); if (!d) return { title: rsPlain(b), date: "", channel: "" };
  const c = d[2].match(RSM.channel); return { title: rsPlain(c ? c[1] : d[2]), date: d[1], channel: c ? rsPlain(c[2]) : "" };
}
const rsWords = s => rsFold(s).replace(RSM.apos, "").split(/[^\p{L}\p{N}]+/u).filter(Boolean);
/** Every spelling of everyone in the catalog, ready to look up. */
function rsNames(people, aka){
  const long = new Map(), short = new Map(), put = (m, k, v) => m.has(k) ? m.get(k).push(v) : m.set(k, [v]);
  for (const p of people) for (const w of [...new Set([p.name, ...rsAliases(p), ...(aka[p.id] || [])].map(n => rsWords(n).join(" ")))].map(x => x.split(" "))) {
    if (w.length === 1 && w[0].length > 2) put(short, w[0], p.id);
    if (w.length > 1) { put(long, w[0], [w, p.id]); const j = w.join(""); if (j.length >= 8) put(long, j, [[j], p.id]); } // "CaraLane"
  }
  return { long, short };
}
/** Who a file name seems to name: [{ id, sure }]. The channel is left out, a name inside a longer known name doesn't
    count, and a one-word name counts only when it stands alone between "vs", "&" or punctuation. */
function rsHits(name, n){
  const title = rsParts(name).title, w = rsWords(title), spans = [], out = new Map();
  w.forEach((x, i) => (n.long.get(x) || []).forEach(([ws, id]) => { if (ws.every((y, k) => w[i + k] === y)) spans.push([i, i + ws.length, id]); }));
  for (const [a, b, id] of spans) if (!spans.some(([c, d, o]) => o !== id && c <= a && d >= b && d - c > b - a)) out.set(id, true);
  const flat = rsFold(title).replace(RSM.apos, "");
  if (n.short.size && RSM.bout.test(flat)) for (const s of flat.replace(RSM.join, "|").split(/[^\p{L}\p{N}\s]+/u)) for (const id of n.short.get(s.trim()) || []) if (!out.has(id)) out.set(id, false);
  return [...out].map(([id, sure]) => ({ id, sure }));
}
/** In time order, tidy, no doubles. */
function rsMarks(l){
  const out = [], seen = new Set();
  for (const m of l.map(m => ({ ms: Math.min(864e5, Math.max(0, Math.floor(Number(m.ms)))), label: String(m.label || "").replace(/\s+/g, " ").trim().slice(0, 120) })).filter(m => Number.isFinite(m.ms)).sort((a, b) => a.ms - b.ms)) {
    const k = m.ms + "|" + m.label; if (seen.has(k) || (!m.label && out.some(o => !o.label && m.ms - o.ms < 1000))) continue; seen.add(k); out.push(m);
  }
  return out.slice(0, RSM.max);
}
/** "1:02:03", "12:40" or "45" → milliseconds, or null. */
function rsTime(s){ const p = String(s).trim().split(":"); if (p.length > 3 || p.some(x => !/^\d{1,4}$/.test(x))) return null; const n = p.map(Number); if (n.slice(1).some(x => x > 59)) return null; const t = n.reduce((a, x) => a * 60 + x, 0) * 1000; return t <= 864e5 ? t : null; }
const rsClock = ms => { const s = Math.max(0, Math.floor(ms / 1000)), p = x => String(x).padStart(2, "0"); return s >= 3600 ? `${Math.floor(s / 3600)}:${p(Math.floor(s / 60) % 60)}:${p(s % 60)}` : `${Math.floor(s / 60)}:${p(s % 60)}`; };
const rsYouTube = u => String(u).match(/(?:youtube\.com\/(?:watch\?(?:[^#]*&)?v=|shorts\/|live\/|embed\/)|youtu\.be\/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])/)?.[1] || null;
const rsFileEmpty = f => !f.people.length && !f.not.length && !f.marks.length;
/** Changes one file's record in u, and drops it when nothing is left in it. */
function rsEditFile(u, name, f){ const k = rsKey(name); if (!k) return; const r = u.files[k] || { name, people: [], not: [], marks: [] }; f(r); r.marks = rsMarks(r.marks); if (rsFileEmpty(r)) delete u.files[k]; else u.files[k] = r; }
const rsLinkTo = (u, name, id) => rsEditFile(u, name, r => { r.people = rsUniq([...r.people, id]); r.not = r.not.filter(x => x !== id); });
const rsNotIn = (u, name, id) => rsEditFile(u, name, r => { r.not = rsUniq([...r.not, id]); r.people = r.people.filter(x => x !== id); });
/** A tidy "other name", or null if there's nothing to match on. */
const rsOtherName = s => { const n = String(s).replace(/\s+/g, " ").trim().slice(0, 80); return (n.match(/[\p{L}\p{N}]/gu) || []).length > 2 ? n : null; };
/** From a file or this browser: a list, or the saved map. Keys are worked out again from the names. */
function rsReadFiles(x){
  const out = {}, ids = a => Array.isArray(a) ? rsUniq(a.filter(i => typeof i === "string" && RS_PID.test(i))) : [];
  for (const r of (Array.isArray(x) ? x : Object.values(rsIsObj(x) ? x : {})).slice(0, 20000)) {
    if (!rsIsObj(r) || typeof r.name !== "string") continue; const name = r.name.slice(0, 400), k = rsKey(name); if (!k) continue;
    const people = ids(r.people), f = { name, people, not: ids(r.not).filter(i => !people.includes(i)), marks: rsMarks((Array.isArray(r.marks) ? r.marks : []).slice(0, 2000).filter(m => rsIsObj(m) && typeof m.ms === "number")) };
    if (!rsFileEmpty(f)) out[k] = out[k] ? rsMergeFile(out[k], f) : f;
  }
  return out;
}
/** Adds only. Where the two disagree about a person, what you decided here stands. */
const rsMergeFile = (x, y) => ({ name: x.name, people: rsUniq([...x.people, ...y.people.filter(i => !x.not.includes(i))]), not: rsUniq([...x.not, ...y.not.filter(i => !x.people.includes(i))]), marks: rsMarks([...x.marks, ...y.marks]) });
const rsMergeFiles = (a, b) => { const o = { ...a }; for (const [k, y] of Object.entries(b)) o[k] = o[k] ? rsMergeFile(o[k], y) : y; return o; };
const rsMinusFiles = (a, b) => Object.fromEntries(Object.entries(a).map(([k, x]) => { const y = b[k]; return [k, y ? { name: x.name, people: x.people.filter(i => !y.people.includes(i)), not: x.not.filter(i => !y.not.includes(i)), marks: x.marks.filter(m => !y.marks.some(n => n.ms === m.ms && n.label === m.label)) } : x]; }).filter(([, f]) => !rsFileEmpty(f)));
