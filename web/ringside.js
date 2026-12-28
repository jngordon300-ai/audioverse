// ---------------- Ringside (browser edition) ----------------
// A private research archive. The catalog is never part of this page: you import your own ringside.json,
// it is checked, and it stays in this browser. Same file format and rules as the Android app (Ringside.kt).
const rsBlankFilter = () => ({ q: "", list: "", group: "", collection: "", fav: false, platform: "", coverage: "" });
const rsFiltered = () => Object.values(RS.f).some(Boolean);
const RS = {
  data: null, before: store.get("av.ringside.before", null), tab: "people", show: "linked", open: null, trail: [], lib: null, from: "", named: null, pending: null, msg: "", back: null,
  // Each tab keeps its own search and filters, so a name typed in People never hides your footage.
  fs: {}, get f(){ return this.fs[this.tab] ||= rsBlankFilter(); }
};
const RS_MAX = 5 * 1024 * 1024, RS_PID = /^P[1-9]\d{0,6}$/, RS_VID = /^V[1-9]\d{0,6}$/;
const rsBlankUser = () => ({ favorites: [], shortlist: [], notes: {}, media: {}, participants: {}, sources: {}, files: {}, aka: {} });
const rsIsObj = o => !!o && typeof o === "object" && !Array.isArray(o);
const rsFold = s => String(s || "").normalize("NFD").replace(/\p{Mn}+/gu, "").toLowerCase().trim();
const rsAliases = p => String(p.alias || "").split(" / ").map(a => a.trim()).filter(Boolean);
const rsUniq = a => [...new Set(a)];
/** https only, a real host, no login in the link. */
function rsSafe(u){ try { const x = new URL(String(u).trim()); return x.protocol === "https:" && x.hostname.includes(".") && !x.username && !x.password && String(u).length <= 2000 ? String(u).trim() : null; } catch { return null; } }
function rsCoverage(v){ const t = rsFold(v.type); return /clip|highlight/.test(t) ? "Clip" : /\bedit(ed)?\b/.test(t) ? "Edit" : t.startsWith("full match") ? "Full match" : "Coverage unknown"; }
function rsDateKind(d){ return /^\d{4}-\d\d-\d\d$/.test(d) ? "Event date" : /^Uploaded \d{4}-\d\d-\d\d$/.test(d) ? "Upload date" : /^Aired \d{4}-\d\d-\d\d$/.test(d) ? "Air date" : "Date as listed"; }
const rsEstimate = m => m > 0 ? `Estimate ${Math.round(m * 15)}–${Math.ceil(m * 37.5)} MB (assumes ${m} min at 2–5 Mbps)` : "";
function rsSearchLinks(n){ const q = encodeURIComponent(n + " wrestling match"); return [["YouTube", "https://www.youtube.com/results?search_query=" + q], ["Dailymotion", `https://www.dailymotion.com/search/${q}/videos`], ["Rumble", "https://rumble.com/search/video?q=" + q]]; }

function rsReadUser(o){
  const u = rsBlankUser(); if (!rsIsObj(o)) return u;
  const strs = (a, ok) => Array.isArray(a) ? rsUniq(a.filter(x => typeof x === "string" && ok(x))) : [];
  const each = (m, f) => Object.fromEntries(Object.entries(rsIsObj(m) ? m : {}).map(([k, v]) => [k, f(v)]).filter(([, v]) => v && v.length));
  u.favorites = strs(o.favorites, x => RS_PID.test(x)); u.shortlist = strs(o.shortlist, x => RS_VID.test(x));
  u.notes = each(o.notes, v => typeof v === "string" ? v.slice(0, 4000) : "");
  u.participants = each(o.participants, v => strs(v, x => RS_PID.test(x))); u.sources = each(o.sources, v => strs(v, rsSafe));
  u.media = each(o.media, v => (Array.isArray(v) ? v : []).filter(m => rsIsObj(m) && /^(content:\/\/|file-name:|jellyfin:\/\/video\/[A-Za-z0-9-]{1,64}$)/.test(m.uri)).map(m => ({ uri: m.uri, name: String(m.name || "") })));
  u.files = rsReadFiles(o.files);
  u.aka = Object.fromEntries(Object.entries(each(o.aka, v => { const seen = new Set(); return (Array.isArray(v) ? v : []).filter(x => typeof x === "string").map(rsOtherName).filter(n => n && !seen.has(rsFold(n)) && seen.add(rsFold(n))).slice(0, 20); })).filter(([k]) => RS_PID.test(k)));
  return u;
}
/** → { bad: [...] } | { catalog, user? } | { selected, total }. Changes nothing. */
function rsRead(text){
  if (text.length > RS_MAX) return { bad: ["The file is larger than 5 MB"] };
  let o; try { o = JSON.parse(text.replace(/^\uFEFF/, "")); } catch { return { bad: ["The file isn't valid JSON"] }; }
  if (Array.isArray(o)) {
    if (!o.length) return { bad: ["The list is empty"] };
    // The standalone page's People export is a plain list of full records.
    if (o.every(r => rsIsObj(r) && RS_PID.test(r.id))) { const r = rsRead(JSON.stringify({ version: "0", people: o, videos: [] })); return r.bad ? r : { catalog: r.catalog, part: "people" }; }
    if (!o.every(r => rsIsObj(r) && RS_VID.test(r.id) && typeof r.selected === "boolean")) return { bad: ["This list isn't a Ringside export (rows need a person ID, or a video ID and a selected flag)"] };
    return { selected: o.filter(r => r.selected).map(r => r.id), total: o.length };
  }
  if (!rsIsObj(o)) return { bad: ["This isn't a Ringside JSON file"] };
  let user, part = ""; if (o.format === "audioverse-ringside") { part = ["people", "footage"].includes(o.part) ? o.part : ""; user = rsReadUser(o.user); o = rsIsObj(o.catalog) ? o.catalog : {}; }
  const bad = [];
  if (o.version == null) bad.push('"version" is missing');
  for (const k of ["people", "videos"]) if (!Array.isArray(o[k])) bad.push(`"${k}" is missing`);
  if (!Array.isArray(o.people) || !Array.isArray(o.videos)) return { bad };
  if (o.people.length + o.videos.length > 20000) return { bad: ["Too many records"] };
  const check = (a, what, ok, more) => { const seen = new Set(); a.forEach((r, i) => {
    if (!rsIsObj(r)) return bad.push(`${what}[${i}] isn't a record`);
    if (typeof r.id !== "string" || !ok.test(r.id)) return bad.push(`${what}[${i}] has no valid ID`);
    if (seen.has(r.id)) return bad.push(`${r.id} appears twice`); seen.add(r.id);
    if (typeof r.name !== "string" || !r.name.trim()) return bad.push(`${r.id} has no name`);
    more(r); }); };
  check(o.people, "people", RS_PID, r => { if (r.reference && !rsSafe(r.reference)) bad.push(`${r.id}: the source link isn't a plain https link`); });
  check(o.videos, "videos", RS_VID, r => { if (!rsSafe(r.url)) bad.push(`${r.id}: the video link isn't a plain https link`);
    if (r.min != null && !(Number(r.min) >= 0)) bad.push(`${r.id}: "min" isn't a number`); });
  return bad.length ? { bad } : { catalog: o, user, part };
}
/** Upsert by ID: incoming values win, unknown fields and missing records are kept, order and IDs never change. */
function rsMerge(a, b, part){
  const up = (x = [], y = []) => { const m = new Map(x.map(r => [r.id, r])); y.forEach(r => m.set(r.id, { ...m.get(r.id), ...r })); return [...m.values()]; };
  // A list of selected records says nothing about the catalog as a whole, so its version doesn't replace yours.
  return { ...a, ...(part && a?.people.length + a?.videos.length ? {} : b), people: up(a?.people, b.people), videos: up(a?.videos, b.videos) };
}
/** Only adds. Your own note wins over an imported one. */
function rsMergeUser(a, b){
  const lists = (x, y, key) => Object.fromEntries(rsUniq([...Object.keys(x), ...Object.keys(y)]).map(k => { const seen = new Set(); return [k, [...(x[k] || []), ...(y[k] || [])].filter(v => !seen.has(key(v)) && seen.add(key(v)))]; }));
  return { favorites: rsUniq([...a.favorites, ...b.favorites]), shortlist: rsUniq([...a.shortlist, ...b.shortlist]), notes: { ...b.notes, ...a.notes },
    media: lists(a.media, b.media, m => m.uri), participants: lists(a.participants, b.participants, x => x), sources: lists(a.sources, b.sources, x => x),
    files: rsMergeFiles(a.files, b.files), aka: lists(a.aka, b.aka, rsFold) };
}
const rsNow = () => RS.data || { catalog: { version: "0", people: [], videos: [] }, user: rsBlankUser() };
function rsApply(i, d){
  if (i.selected) return { catalog: d.catalog, user: { ...d.user, shortlist: rsUniq([...d.user.shortlist, ...i.selected]) } };
  return { catalog: rsMerge(d.catalog, i.catalog, i.part), user: i.user ? rsMergeUser(d.user, i.user) : d.user };
}
/** What's in a and not in b. A note counts as the same only if its text is the same. */
function rsUserMinus(a, b){
  const lists = (x, y, key) => Object.fromEntries(Object.entries(x).map(([k, l]) => { const gone = new Set((y[k] || []).map(key)); return [k, l.filter(v => !gone.has(key(v)))]; }).filter(([, l]) => l.length));
  return { favorites: a.favorites.filter(x => !b.favorites.includes(x)), shortlist: a.shortlist.filter(x => !b.shortlist.includes(x)), notes: Object.fromEntries(Object.entries(a.notes).filter(([k, v]) => b.notes[k] !== v)),
    media: lists(a.media, b.media, m => m.uri), participants: lists(a.participants, b.participants, x => x), sources: lists(a.sources, b.sources, x => x),
    files: rsMinusFiles(a.files, b.files), aka: lists(a.aka, b.aka, x => x) };
}
/** Takes an import back: the catalog returns to the copy, and only what the import itself added to your side is removed.
    Copies made by 0.24.0 don't list that, so then everything of yours is kept. */
const rsUndo = (copy, now) => ({ catalog: copy.catalog, user: copy.added ? rsUserMinus(now, rsReadUser(copy.added)) : now });
/** "" is everything. "people" is your favorites and "footage" your shortlist, with only the notes and links on those records. */
function rsExport(part){
  const { catalog: c, user: u } = rsNow(), s = new Set(part === "people" ? u.favorites : u.shortlist), pick = m => Object.fromEntries(Object.entries(m).filter(([k]) => s.has(k)));
  const d = !part ? { catalog: c, user: u } : part === "people" ? { catalog: { ...c, people: c.people.filter(p => s.has(p.id)), videos: [] }, user: { ...rsBlankUser(), favorites: u.favorites, notes: pick(u.notes), aka: pick(u.aka), files: Object.fromEntries(Object.entries(u.files).map(([k, f]) => [k, { ...f, people: f.people.filter(x => s.has(x)), not: [] }]).filter(([, f]) => f.people.length)) } }
    : { catalog: { ...c, people: [], videos: c.videos.filter(v => s.has(v.id)) }, user: { ...rsBlankUser(), shortlist: u.shortlist, notes: pick(u.notes), media: pick(u.media), participants: pick(u.participants), sources: pick(u.sources), files: (keys => Object.fromEntries(Object.entries(u.files).filter(([k]) => keys.has(k))))(new Set(Object.values(pick(u.media)).flat().map(m => rsKey(m.name)))) } };
  return { format: "audioverse-ringside", formatVersion: 1, part: part || "all", ...d, user: { ...d.user, files: Object.values(d.user.files) } };
}
/** The whole state is one value, so a save lands completely or not at all. */
function rsWrite(d){ try { localStorage.setItem("av.ringside", JSON.stringify(d)); RS.data = d; return true; } catch { RS.msg = "Couldn't save: this browser's storage is full or turned off."; return false; } }
// While a match is playing in Watch only its own strip is redrawn, so the picture never blinks.
const rsEdit = f => { const u = structuredClone(rsNow().user); f(u); rsWrite({ catalog: rsNow().catalog, user: u }); S.tab === "watch" ? rsStripDraw() : render(); };
{ const d = store.get("av.ringside", null); if (d) { const r = rsRead(JSON.stringify({ format: "audioverse-ringside", ...d })); if (r.catalog) RS.data = { catalog: r.catalog, user: r.user }; else RS.msg = "The saved catalog couldn't be read. Import your file again."; } }

function rsHit(q, id, ...fields){
  const f = rsFold(q); if (!f) return true; if (/^[pv]\d+$/.test(f)) return id.toLowerCase() === f;
  const hay = rsFold(fields.join(" | ")); return hay.includes(f) || f.split(/\s+/).every(w => hay.includes(w));
}
const rsPeople = (q = RS.f.q, all = false) => rsNow().catalog.people.filter(p => (all || ((!RS.f.list || p.list === RS.f.list) && (!RS.f.group || p.group === RS.f.group) && (!RS.f.collection || p.collection === RS.f.collection) && (!RS.f.fav || rsNow().user.favorites.includes(p.id)))) && rsHit(q, p.id, p.name, p.alias));
const rsVideos = () => rsNow().catalog.videos.filter(v => (RS.tab !== "shortlist" || rsNow().user.shortlist.includes(v.id)) && (!RS.f.platform || v.platform === RS.f.platform) && (!RS.f.coverage || rsCoverage(v) === RS.f.coverage) && rsHit(RS.f.q, v.id, v.name, v.show));
function rsSuggest(v){ const n = s => " " + rsFold(s).replace(/[^\p{L}\p{N}]+/gu, " ").trim() + " ", t = n(v.name);
  return rsNow().catalog.people.filter(p => [p.name, ...rsAliases(p)].some(x => n(x).length > 4 && t.includes(n(x)))); }

// ---- your matches: the videos this page can see now, plus what you've linked that isn't open here.
/** Names are looked up again only when the videos, the catalog or your other names change. */
function rsLibrary(){
  const d = rsNow(), aka = JSON.stringify(d.user.aka), c = RS.lib; if (c && c.videos === S.videos && c.people === d.catalog.people && c.aka === aka) return c;
  const items = new Map(), hits = new Map(), n = rsNames(d.catalog.people, d.user.aka);
  for (const v of S.videos) { const k = rsKey(v.name); if (k && !items.has(k)) items.set(k, v); }
  for (const [k, v] of items) { const h = rsHits(v.name, n); if (h.length) hits.set(k, h); }
  return RS.lib = { videos: S.videos, people: d.catalog.people, aka, items, hits };
}
function rsMatches(){
  const u = rsNow().user, { items, hits } = rsLibrary(), leads = {}, names = new Map();
  for (const [v, l] of Object.entries(u.media)) for (const m of l) { const k = rsKey(m.name); if (k) { (leads[k] ||= []).push(v); if (!names.has(k)) names.set(k, m.name); } }
  for (const [k, f] of Object.entries(u.files)) names.set(k, f.name);
  for (const [k, v] of items) names.set(k, v.name);
  return [...names].map(([k, name]) => { const f = u.files[k], vs = leads[k] || [], people = rsUniq([...(f?.people || []), ...vs.flatMap(v => u.participants[v] || [])]);
    return { k, name, video: items.get(k), ...rsParts(name), people, leads: vs, marks: f?.marks || [], hints: (hits.get(k) || []).filter(h => !people.includes(h.id) && !(f?.not || []).includes(h.id)) }; });
}
const rsWho = id => rsNow().catalog.people.find(p => p.id === id)?.name || id;
const rsPlaceText = m => { const p = m.video && wpPlace(m.video.file); return !p ? "" : p.pos > 5 ? `Resume at ${rsClock(p.pos * 1000)}` : p.done ? "✓ Watched" : ""; };
const rsMatchSub = m => [m.people.map(rsWho).join(", "), m.date, rsPlaceText(m), m.marks.length ? `${m.marks.length} bookmark${m.marks.length === 1 ? "" : "s"}` : "", m.video ? "" : "not open in this browser"].filter(Boolean).join(" · ");
const rsMatchRow = m => `<div class="item"><button class="link grow" style="text-align:left;min-width:0" data-rs="open" data-id="F:${esc(m.k)}"><div class="t" style="color:var(--t);white-space:normal">${esc(m.title)}</div><div class="d" style="white-space:normal">${esc(rsMatchSub(m))}</div></button>${m.video ? `<button class="icon" data-rs="play" data-id="${esc(m.k)}" aria-label="Play ${esc(m.title)}">▶</button>` : ""}</div>`;
const RS_SHOW = [["linked", "Linked"], ["review", "To review"], ["continue", "Continue"], ["marked", "Bookmarked"], ["all", "All videos"]];
function rsMatchList(){
  let l = rsMatches(); const q = rsFold(RS.f.q).split(/\s+/).filter(Boolean), alias = Object.fromEntries(rsNow().catalog.people.map(p => [p.id, p.name + " " + (p.alias || "")]));
  if (RS.show === "review") {
    const by = new Map(); for (const m of l) for (const h of m.hints) by.set(h.id, (by.get(h.id) || 0) + 1);
    const rows = [...by].filter(([id]) => q.every(w => rsFold(alias[id]).includes(w))).sort((a, b) => b[1] - a[1]);
    return `<p class="mut">Names found in your file names. Open a person to tick the matches they're really in.</p><div class="list">${rows.map(([id, n]) => `<div class="item"><button class="link grow" style="text-align:left" data-rs="review" data-id="${id}"><div class="t" style="color:var(--t)">${esc(rsWho(id))}</div><div class="d">${n} to check</div></button></div>`).join("") || `<p class="mut">${S.videos.length ? "Nothing to review." : "Add your wrestling folder in Library › + Add music folder (videos in it count too), then come back."}</p>`}</div>`;
  }
  l = l.filter(m => q.every(w => rsFold([m.title, m.channel, m.date, ...m.people.map(p => alias[p] || ""), ...m.marks.map(x => x.label)].join(" ")).includes(w)));
  if (RS.show === "linked") l = l.filter(m => m.people.length || m.leads.length); else if (RS.show === "marked") l = l.filter(m => m.marks.length); else if (RS.show === "continue") l = l.filter(m => m.video && (wpPlace(m.video.file)?.pos || 0) > 5);
  l.sort((a, b) => (b.date > a.date) - (b.date < a.date));
  const none = { linked: "No linked matches yet. Start with To review.", continue: "Nothing half-watched.", marked: "No bookmarks yet. Play a match and press + Bookmark.", all: "No videos here yet. Add a folder in Library." }[RS.show];
  return `<div class="mut" role="status">${l.length} shown${l.length > 300 ? " · first 300 below, search to narrow" : ""}</div><div class="list">${l.slice(0, 300).map(rsMatchRow).join("") || `<p class="mut">${q.length ? "Nothing matches your search." : none}</p>`}</div>`;
}
function rsReview(id){
  const l = rsMatches().filter(m => m.hints.some(h => h.id === id)).sort((a, b) => (b.date > a.date) - (b.date < a.date)); if (!l.length) return modal("");
  modal(`<b>Which of these is ${esc(rsWho(id))} in?</b><p class="mut">Tick the ones you're sure of. Unticked ones stay here for later. Not in it takes a match off this list for good.</p><div class="list" style="max-height:50vh;overflow:auto">${l.map(m => { const h = m.hints.find(x => x.id === id); return `<div class="item"><label class="grow" style="cursor:pointer;display:flex;gap:10px;align-items:flex-start;min-width:0"><input type="checkbox" data-rsrev="${esc(m.k)}" ${h.sure ? "checked" : ""}> <span class="grow" style="min-width:0"><span class="t" style="white-space:normal;display:block">${esc(m.title)}</span><span class="d" style="display:block;white-space:normal">${esc([m.date, m.channel, h.sure ? "" : "one-word name: check"].filter(Boolean).join(" · "))}</span></span></label><button data-rs="revnot" data-id="${esc(m.k)}" data-p="${id}">Not in it</button></div>`; }).join("")}</div>
    <div class="row"><button class="pri" data-rs="revsave" data-id="${id}">Link ticked</button><button data-rs="cancel">Close</button></div>`);
}
/** Video leads a file might be. Never linked without you. */
function rsLeadHints(m){
  const c = rsNow().catalog, u = rsNow().user, who = [...m.people, ...m.hints.filter(h => h.sure).map(h => h.id)];
  return c.videos.filter(v => !m.leads.includes(v.id)).map(v => { const y = rsYouTube(v.url); if (y && m.name.includes(y)) return [v, true]; const k = u.participants[v.id] || rsSuggest(v).map(p => p.id); return k.length > 1 && k.every(p => who.includes(p)) ? [v, false] : null; }).filter(Boolean);
}
const rsMarkRows = (m, small) => m.marks.map((x, i) => small ? `<button class="chip" data-rs="jump" data-ms="${x.ms}">${rsClock(x.ms)}${x.label ? " " + esc(x.label) : ""}</button>` :
  `<div class="row"><button class="link grow" style="text-align:left" data-rs="play" data-id="${esc(m.k)}" data-ms="${x.ms}" ${m.video ? "" : "disabled"}>▶ ${rsClock(x.ms)} ${esc(x.label || "Bookmark")}</button><button class="icon" data-rs="markname" data-id="${esc(m.k)}" data-n="${i}" aria-label="Rename bookmark">✎</button><button class="icon" data-rs="markdel" data-id="${esc(m.k)}" data-n="${i}" aria-label="Remove bookmark">✕</button></div>`).join("");
function rsMatchView(m, back, msg){
  const c = rsNow().catalog, id = esc(m.k), place = m.video && wpPlace(m.video.file), at = place?.pos > 5;
  return back + `<h2>${esc(m.title)}</h2>` + msg + rsFact("Date in the file name", m.date) + rsFact("Channel", m.channel) + rsFact("File", m.name) + (m.video ? (m.video.folder === m.video.name ? "" : rsFact("Folder", m.video.folder)) : "") + rsHead("Watch") +
    (m.video ? `<div class="row"><button class="pri" data-rs="play" data-id="${id}">▶ ${at ? "Resume at " + rsClock(place.pos * 1000) : "Play"}</button>${at ? `<button data-rs="play" data-id="${id}" data-ms="0">From the start</button>` : ""}${place?.done ? `<span class="mut">✓ Watched</span>` : ""}</div>` : `<p class="mut">This file isn't open in this browser. Add its folder in Library, or play it in the Android app. Your links and bookmarks stay either way.</p>`) +
    rsHead("People in this match") + m.people.map(p => `<div class="row"><button class="link grow" style="text-align:left" data-rs="open" data-id="${p}">${esc(rsWho(p))}</button>${(rsNow().user.files[m.k]?.people || []).includes(p) ? `<button class="icon" data-rs="funlink" data-id="${id}" data-p="${p}" aria-label="Remove ${esc(rsWho(p))}">✕</button>` : `<span class="mut">from the video lead</span>`}</div>`).join("") +
    m.hints.map(h => `<div class="row"><span class="grow">${esc(rsWho(h.id))} <span class="mut">${h.sure ? "named in the title" : "one-word name: check"}</span></span><button data-rs="flink" data-id="${id}" data-p="${h.id}">✓ Yes</button><button data-rs="fnot" data-id="${id}" data-p="${h.id}">Not in it</button></div>`).join("") +
    `<div class="row"><input type="text" id="rsWho" placeholder="Add by name or ID" style="flex:1"><button data-rs="fadd" data-id="${id}">Add</button></div>` +
    rsHead("Bookmarks") + (rsMarkRows(m) || `<p class="mut">Press + Bookmark while it plays, or type a time.</p>`) + `<div class="row"><input type="text" id="rsAt" placeholder="12:40" aria-label="Time" style="width:90px"><input type="text" id="rsLabel" placeholder="What happens" maxlength="120" style="flex:1"><button data-rs="markadd" data-id="${id}">Add</button></div>` +
    rsHead("Video lead") + m.leads.map(v => `<div><button class="link" data-rs="open" data-id="${v}">${esc(c.videos.find(x => x.id === v)?.name || v)}</button></div>`).join("") + rsLeadHints(m).map(([v, same]) => `<div class="row"><span class="grow">${esc(v.name)} <span class="mut">${same ? "same video ID" : `same people, maybe a different match: check the date (${esc(v.date || "none listed")})`}</span></span><button data-rs="leadlink" data-id="${id}" data-v="${v.id}">It's this one</button></div>`).join("") + (m.leads.length || rsLeadHints(m).length ? "" : `<p class="mut">None of your video leads look like this file.</p>`);
}
/** The strip under a playing match in Watch. */
const rsPlaying = () => { const f = WP.file; if (!f || !rsNow().catalog.people.length) return null; const k = rsKey(f.name), m = rsMatches().find(x => x.k === k); return m && (m.people.length || m.leads.length || m.marks.length || m.hints.length) ? m : RS.from === k ? m || { k, name: f.name, marks: [] } : null; };
const rsStrip = () => { const m = rsPlaying(); return m ? `<div class="row"><button data-rs="mark">+ Bookmark</button>${RS.named ? `<input type="text" id="rsNew" maxlength="120" placeholder="Name it (optional)" aria-label="Name this bookmark"><button data-rs="marknew">Save name</button>` : ""}<div class="chips" style="margin:0">${rsMarkRows(m, true)}</div><button class="link" data-rs="tomatch">Ringside ›</button></div>` : ""; };
const rsStripDraw = () => { const e = $("#rsStrip"); if (e) e.innerHTML = rsStrip(); };

// ---- screens. Everything from a file is escaped; links are checked again before they are drawn.
const rsLink = (n, u) => rsSafe(u) ? `<a class="chip" target="_blank" rel="noopener noreferrer" href="${esc(rsSafe(u))}" style="text-decoration:none;color:var(--a)">${esc(n)} ↗</a>` : "";
const rsFact = (l, v) => v ? `<div><span class="mut">${esc(l)}</span> ${esc(v)}</div>` : "";
const rsHead = t => `<h3 style="margin:16px 0 4px;font-size:15px">${esc(t)}</h3>`;
function rsRows(){
  if (RS.tab === "matches") return rsMatchList();
  const ppl = RS.tab === "people", rows = ppl ? rsPeople() : rsVideos(), on = new Set(ppl ? rsNow().user.favorites : rsNow().user.shortlist);
  return `<div class="mut" role="status">${rows.length} shown${ppl ? "" : " · sizes are estimates"}</div><div class="list">` + (rows.map(r => `<div class="item"><button class="link grow" style="text-align:left;min-width:0" data-rs="open" data-id="${r.id}"><div class="t" style="color:var(--t);white-space:normal">${esc(r.name)}</div><div class="d" style="white-space:normal">${esc([r.id, ...(ppl ? [r.alias, r.group] : [r.show, r.date, rsCoverage(r)])].filter(Boolean).join(" · "))}</div></button>
    <button class="icon" data-rs="${ppl ? "fav" : "short"}" data-id="${r.id}" aria-pressed="${on.has(r.id)}" aria-label="${ppl ? "Favorite" : "Shortlist"} ${esc(r.name)}">${on.has(r.id) ? (ppl ? "★" : "✓") : (ppl ? "☆" : "+")}</button></div>`).join("") || `<p class="mut">${RS.tab === "shortlist" && !on.size ? "Tap + on a match to shortlist it." : "Nothing matches your search and filters."}</p>`) + "</div>";
}
function rsPick(key, label, vals){ vals = rsUniq(vals.filter(Boolean)); return vals.length ? `<select data-rsf="${key}" aria-label="${label}" style="background:var(--s);border:1px solid var(--l);border-radius:10px;padding:7px"><option value="">Any ${label.toLowerCase()}</option>${vals.map(v => `<option ${RS.f[key] === v ? "selected" : ""}>${esc(v)}</option>`).join("")}</select>` : ""; }
function rsNote(id){ return rsHead("My note") + `<textarea id="rsNote" maxlength="4000" placeholder="Saved in this browser only">${esc(rsNow().user.notes[id] || "")}</textarea><div><button data-rs="note" data-id="${id}">Save note</button></div>`; }
VIEWS.ringside = function(){
  const { catalog: c, user: u } = rsNow(), msg = RS.msg ? `<div class="card" role="status">${esc(RS.msg)} <button class="link" data-rs="okmsg">OK</button></div>` : "";
  const p = c.people.find(x => x.id === RS.open), v = c.videos.find(x => x.id === RS.open), back = `<button class="link" data-rs="back" id="rsBack">‹ Ringside</button>`;
  if (RS.open?.startsWith("F:")) { const k = RS.open.slice(2), m = rsMatches().find(x => x.k === k); if (m) return rsMatchView(m, back, msg); RS.open = null; }
  if (p) return back + `<h2>${esc(p.name)}</h2>` + msg + rsFact("ID", p.id) + rsFact("Also known as", rsAliases(p).join(", ")) + rsFact("Group", p.group) + rsFact("List", p.list) + rsFact("Collection", p.collection) + rsFact("Catalog note", p.note) +
    `<p class="mut">Groups, lists and collections are editorial choices, not verified facts about a person.</p><button class="pri" data-rs="fav" data-id="${p.id}">${u.favorites.includes(p.id) ? "★ Favorite" : "☆ Add to favorites"}</button>` +
    (() => { const all = rsMatches(), mine = all.filter(m => m.people.includes(p.id)).sort((a, b) => (b.date > a.date) - (b.date < a.date)), n = all.filter(m => m.hints.some(h => h.id === p.id)).length;
      return (mine.length || n ? rsHead(`Matches you have (${mine.length})`) : "") + (n ? `<div><button class="pri" data-rs="review" data-id="${p.id}">Review ${n} suggested</button></div>` : "") + (mine.length ? `<div class="list">${mine.slice(0, 200).map(rsMatchRow).join("")}</div>` : ""); })() +
    (rsSafe(p.reference) ? rsHead("Source") + rsLink("Source", p.reference) : "") + rsUniq([p.name, ...rsAliases(p)]).map(n => rsHead(`Search for “${n}”`) + `<div class="chips">${rsSearchLinks(n).map(l => rsLink(...l)).join("")}</div>`).join("") + rsHead("Other names in your files") + `<p class="mut">Ring names your files use that the catalog doesn't list.</p>` + (u.aka[p.id] || []).map((n, i) => `<div class="row"><span class="grow">${esc(n)}</span><button class="icon" data-rs="delaka" data-id="${p.id}" data-n="${i}" aria-label="Remove ${esc(n)}">✕</button></div>`).join("") + `<div class="row"><input type="text" id="rsAka" maxlength="80" placeholder="Another ring name" style="flex:1"><button data-rs="addaka" data-id="${p.id}">Add</button></div>` +
    (() => { const m = c.videos.filter(x => (u.participants[x.id] || []).includes(p.id)); return m.length ? rsHead("Video leads you've confirmed") + m.map(x => `<div><button class="link" data-rs="open" data-id="${x.id}">${esc(x.name)}</button></div>`).join("") : ""; })() + rsNote(p.id);
  if (v) { const ids = u.participants[v.id] || [], who = rsUniq([...rsSuggest(v), ...c.people.filter(x => ids.includes(x.id))]);
    return back + `<h2>${esc(v.name)}</h2>` + msg + rsFact("ID", v.id) + rsFact("Show", v.show) + rsFact(rsDateKind(v.date || ""), v.date) + rsFact("Coverage", rsCoverage(v)) + rsFact("Listed as", v.type) + `<p class="mut">${esc(rsEstimate(Number(v.min)))}</p>
    <button class="pri" data-rs="short" data-id="${v.id}">${u.shortlist.includes(v.id) ? "✓ On your shortlist" : "+ Shortlist"}</button>` + rsHead("Watch") + `<div class="chips">${rsLink(v.platform || "Open link", v.url)}${(u.sources[v.id] || []).map((s, i) => rsLink(new URL(s).hostname, s) + `<button class="icon" data-rs="delsrc" data-id="${v.id}" data-n="${i}" aria-label="Remove source">✕</button>`).join("")}</div>
    ${(u.media[v.id] || []).map(m => `<div class="mut">Linked file: <button class="link" data-rs="open" data-id="F:${esc(rsKey(m.name))}">${esc(rsParts(m.name).title)}</button></div>`).join("")}
    <div class="row"><input type="text" id="rsSrc" placeholder="Another https:// source for this match" style="flex:1"><button data-rs="addsrc" data-id="${v.id}">Add</button></div>` +
    rsHead("People in this match") + `<p class="mut">Suggested from the title. Tick only the ones you've checked.</p>` + (who.map(x => `<label style="display:block;padding:4px 0"><input type="checkbox" data-rsp="${x.id}" data-id="${v.id}" ${ids.includes(x.id) ? "checked" : ""}> ${esc(x.name)} <span class="mut">${x.id}</span></label>`).join("") || `<p class="mut">No names recognised.</p>`) +
    `<div class="row"><input type="text" id="rsWho" placeholder="Add by name or ID" style="flex:1"><button data-rs="addwho" data-id="${v.id}">Add</button></div>` + rsNote(v.id); }
  const empty = !c.people.length && !c.videos.length;
  return `<div class="row"><div style="flex:1 1 240px"><h2>Ringside</h2><div class="sub">${empty ? "Your private wrestling archive" : `${c.people.length} people · ${c.videos.length} video leads · catalog ${esc(c.version)}`}</div></div>
    ${empty ? "" : `<button data-rs="import">Import</button><button data-rs="export">Export</button>`}${RS.before ? `<button data-rs="undo">Undo last import</button>` : ""}</div>` + msg +
    (empty ? `<div class="card"><b>Add your catalog</b><p class="mut">Pick your ringside.json file once. It's checked first, then kept in this browser and works offline. Nothing is uploaded.</p><button class="pri" data-rs="import">Import ringside.json</button></div>` :
    `<div class="chips">${[["people", "People"], ["matches", "Matches"], ["footage", "Footage"], ["shortlist", "Shortlist " + u.shortlist.length]].map(([k, l]) => `<button class="chip ${RS.tab === k ? "on" : ""}" data-rs="tab" data-k="${k}">${l}</button>`).join("")}</div>
    <input type="search" id="rsQ" value="${esc(RS.f.q)}" placeholder="${RS.tab === "people" ? "Name, alias or ID" : RS.tab === "matches" ? "Title, person or bookmark" : "Match, show or ID"}" aria-label="Search Ringside">
    <div class="row" style="margin:8px 0">${RS.tab === "people" ? rsPick("list", "List", c.people.map(x => x.list)) + rsPick("group", "Group", c.people.map(x => x.group)) + rsPick("collection", "Collection", c.people.map(x => x.collection)) + `<button data-rs="favonly" aria-pressed="${RS.f.fav}">${RS.f.fav ? "★ Favorites only" : "☆ Favorites"}</button>` : RS.tab === "matches" ? RS_SHOW.map(([k, l]) => `<button class="chip ${RS.show === k ? "on" : ""}" data-rs="show" data-k="${k}">${l}</button>`).join("") : rsPick("platform", "Site", c.videos.map(x => x.platform)) + rsPick("coverage", "Coverage", ["Full match", "Edit", "Clip", "Coverage unknown"])}<button id="rsClear" data-rs="clear" style="${rsFiltered() ? "" : "display:none"}">✕ Clear filters</button></div>
    <div id="rsRows">${rsRows()}</div>`);
};

function rsPreview(i){
  const d = rsNow(), canon = o => Array.isArray(o) ? "[" + o.map(canon) + "]" : rsIsObj(o) ? "{" + Object.keys(o).sort().map(k => JSON.stringify(k) + ":" + canon(o[k])) + "}" : JSON.stringify(o);
  if (i.bad) return modal(`<b>Can't import this file</b><div class="list">${i.bad.slice(0, 8).map(b => `<div>• ${esc(b)}</div>`).join("")}${i.bad.length > 8 ? `<div>…and ${i.bad.length - 8} more</div>` : ""}</div><p class="mut">Nothing was changed.</p><div class="row"><button data-rs="cancel">OK</button></div>`);
  RS.pending = i; const n = rsApply(i, d), adds = n.user.shortlist.length - d.user.shortlist.length;
  const cnt = k => { const m = new Map(d.catalog[k].map(r => [r.id, canon(r)])); return [n.catalog[k].filter(r => !m.has(r.id)).length, n.catalog[k].filter(r => m.has(r.id) && m.get(r.id) !== canon(r)).length]; };
  const mf = Object.entries(n.user.files).filter(([k, f]) => canon(f) !== canon(d.user.files[k] || null)).length, sum = a => Object.values(a).flat().length, mn = sum(n.user.aka) - sum(d.user.aka);
  const [pn, pc] = cnt("people"), [vn, vc] = cnt("videos");
  modal(`<b>Import this file?</b><div>${i.selected ? `<p>Footage export: ${i.selected.length} of ${i.total} selected, ${adds} new for your shortlist</p>` : `<p>${i.part ? (i.part === "people" ? `People list: ${i.catalog.people.length} people` : `Footage list: ${i.catalog.videos.length} video leads`) + ". Nothing outside it changes." : `Catalog ${esc(i.catalog.version)}: ${i.catalog.people.length} people, ${i.catalog.videos.length} video leads`}</p><div>People: ${pn} new, ${pc} updated</div><div>Videos: ${vn} new, ${vc} updated</div>${adds ? `<div>Shortlist: ${adds} added</div>` : ""}${mf ? `<div>Your matches: links or bookmarks added to ${mf}</div>` : ""}${mn ? `<div>Other ring names: ${mn} added</div>` : ""}`}</div>
    <p class="mut">Your favorites, shortlist, notes and links are never removed.</p><div class="row"><button class="pri" data-rs="confirm">Import</button><button data-rs="cancel">Cancel</button></div>`);
}
document.body.insertAdjacentHTML("beforeend", '<input type="file" id="rsInput" accept=".json,application/json" hidden>');
$("#rsInput").onchange = async e => { const f = e.target.files[0]; e.target.value = ""; if (!f) return; rsPreview(f.size > RS_MAX ? { bad: ["The file is larger than 5 MB"] } : rsRead(await f.text())); };
/** The one person a typed name or ID means, or null with a message. */
function rsOne(q){ const m = q.trim() ? rsPeople(q, true) : []; if (m.length === 1) return m[0].id; RS.msg = m.length ? `${m.length} people match. Type more of the name or use the ID.` : "Nobody matches that."; render(); return null; }
const rsNameOf = k => rsMatches().find(m => m.k === k)?.name || k;
document.addEventListener("click", e => {
  const el = e.target.closest("[data-rs]"); if (!el) return; const id = el.dataset.id, flip = (a, x) => a.includes(x) ? a.filter(y => y !== x) : [...a, x];
  switch (el.dataset.rs) {
    case "import": $("#rsInput").click(); break;
    case "cancel": RS.pending = null; modal(""); break;
    case "confirm": { const i = RS.pending, old = RS.data; RS.pending = null; modal(""); if (!i) break;
      // Keep the copy from before the import first; if either save fails, nothing changes.
      const next = rsApply(i, rsNow());
      try { localStorage.setItem("av.ringside.before", JSON.stringify({ ...rsNow(), added: rsUserMinus(next.user, rsNow().user) })); } catch { RS.msg = "Nothing was changed: couldn't save the import."; render(); break; }
      if (rsWrite(next)) { RS.before = store.get("av.ringside.before", null); RS.msg = "Imported."; } else { RS.data = old; } render(); break; }
    case "undo": if (RS.before && rsWrite(rsUndo(RS.before, rsNow().user))) { RS.before = null; try { localStorage.removeItem("av.ringside.before"); } catch {} RS.open = null; RS.trail = []; RS.msg = "The last import was undone. Your own notes, favorites and links were kept."; } render(); break;
    case "export": { const u = rsNow().user, row = (part, label, n) => `<div><button data-rs="save" data-part="${part}" ${n === 0 ? "disabled" : ""}>${label}</button></div>`;
      modal(`<b>Export</b><div style="margin:12px 0;display:grid;gap:8px;justify-items:start">${row("", "Complete database")}${row("people", `Selected people (${u.favorites.length} favorite${u.favorites.length === 1 ? "" : "s"})`, u.favorites.length)}${row("footage", `Selected footage (${u.shortlist.length} shortlisted)`, u.shortlist.length)}</div><p class="mut">Each file includes your notes on what's in it. Treat it as private. AudioVerse can import all three.</p><div class="row"><button data-rs="cancel">Cancel</button></div>`); break; }
    case "save": { const part = el.dataset.part, a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([JSON.stringify(rsExport(part), null, 2)], { type: "application/json" })); a.download = `ringside-${part || "complete"}.json`; a.click(); modal(""); setTimeout(() => URL.revokeObjectURL(a.href), 5000); break; }
    case "tab": RS.tab = el.dataset.k; RS.trail = []; render(); break;
    case "show": RS.show = el.dataset.k; render(); break;
    case "clear": RS.fs[RS.tab] = rsBlankFilter(); render(); $("#rsQ")?.focus(); break;
    case "favonly": RS.f.fav = !RS.f.fav; render(); break;
    case "open": if (RS.open) RS.trail.push(RS.open); else RS.back = id; RS.open = id; render(); $("#main").scrollTop = 0; $("#rsBack")?.focus(); break;
    case "back": RS.open = RS.trail.pop() || null; render(); if (RS.open) $("#rsBack")?.focus(); else [...document.querySelectorAll("[data-rs=open]")].find(b => b.dataset.id === RS.back)?.focus(); break;
    case "review": rsReview(id); break;
    case "revsave": { const by = new Map(rsMatches().map(m => [m.k, m.name])), rows = [...document.querySelectorAll("[data-rsrev]")].map(b => [by.get(b.dataset.rsrev), b.checked]); modal(""); rsEdit(u => rows.forEach(([n, on]) => { if (n && on) rsLinkTo(u, n, id); })); break; }
    case "revnot": rsEdit(u => rsNotIn(u, rsNameOf(id), el.dataset.p)); el.closest(".item").remove(); break;
    case "play": { const m = rsMatches().find(x => x.k === id); if (!m?.video) break; RS.from = id; RS.named = null; S.tab = "watch"; wpOpenFile(m.video.file, el.dataset.ms == null ? null : Number(el.dataset.ms) / 1000); break; }
    case "jump": { const v = wpV(); if (v) { v.currentTime = Number(el.dataset.ms) / 1000; v.play().catch(() => {}); } break; }
    case "mark": { const v = wpV(), f = WP.file; if (!v || !f) break; const ms = Math.floor(v.currentTime * 1000); RS.named = { name: f.name, ms }; rsEdit(u => rsEditFile(u, f.name, r => { r.marks = [...r.marks, { ms, label: "" }]; })); $("#rsNew")?.focus(); break; }
    case "marknew": { const n = RS.named, t = $("#rsNew").value; RS.named = null; rsEdit(u => rsEditFile(u, n.name, r => { const x = r.marks.find(y => y.ms === n.ms && !y.label); if (x) x.label = t; })); break; }
    case "tomatch": { const m = rsPlaying(); if (!m) break; wpClose(); RS.tab = "matches"; RS.trail = []; RS.back = RS.open = "F:" + m.k; S.tab = "ringside"; render(); $("#main").scrollTop = 0; break; }
    case "markadd": { const t = rsTime($("#rsAt").value), l = $("#rsLabel").value; if (t == null) { RS.msg = "Type the time like 12:40 or 1:02:03."; render(); } else rsEdit(u => rsEditFile(u, rsNameOf(id), r => { r.marks = [...r.marks, { ms: t, label: l }]; })); break; }
    case "markname": { const x = rsNow().user.files[id]?.marks[+el.dataset.n]; if (x) modal(`<b>Name the bookmark at ${rsClock(x.ms)}</b><p><input type="text" id="rsRen" maxlength="120" value="${esc(x.label)}" style="width:100%"></p><div class="row"><button class="pri" data-rs="markren" data-id="${esc(id)}" data-n="${el.dataset.n}">Save</button><button data-rs="cancel">Cancel</button></div>`); $("#rsRen")?.focus(); break; }
    case "markren": { const t = $("#rsRen").value; modal(""); rsEdit(u => rsEditFile(u, rsNameOf(id), r => { r.marks[+el.dataset.n].label = t; })); break; }
    case "markdel": rsEdit(u => rsEditFile(u, rsNameOf(id), r => { r.marks.splice(+el.dataset.n, 1); })); break;
    case "flink": rsEdit(u => rsLinkTo(u, rsNameOf(id), el.dataset.p)); break;
    case "fnot": rsEdit(u => rsNotIn(u, rsNameOf(id), el.dataset.p)); break;
    case "funlink": rsEdit(u => rsEditFile(u, rsNameOf(id), r => { r.people = r.people.filter(p => p !== el.dataset.p); })); break;
    case "fadd": { const m = rsOne($("#rsWho").value); if (m) rsEdit(u => rsLinkTo(u, rsNameOf(id), m)); break; }
    case "leadlink": rsEdit(u => { const n = rsNameOf(id), l = u.media[el.dataset.v] ||= []; if (!l.some(m => rsKey(m.name) === id)) l.push({ uri: "file-name:" + encodeURIComponent(n), name: n }); }); break;
    case "addaka": { const n = rsOtherName($("#rsAka").value); if (!n) { RS.msg = "Type a name of at least three letters."; render(); } else rsEdit(u => { const l = u.aka[id] ||= []; if (!l.some(x => rsFold(x) === rsFold(n))) l.push(n); }); break; }
    case "delaka": rsEdit(u => { u.aka[id].splice(+el.dataset.n, 1); if (!u.aka[id].length) delete u.aka[id]; }); break;
    case "okmsg": RS.msg = ""; render(); break;
    case "fav": rsEdit(u => { u.favorites = flip(u.favorites, id); }); break;
    case "short": rsEdit(u => { u.shortlist = flip(u.shortlist, id); }); break;
    case "note": { const t = $("#rsNote").value.trim(); RS.msg = "Note saved."; rsEdit(u => { if (t) u.notes[id] = t; else delete u.notes[id]; }); break; }
    case "addsrc": { const s = rsSafe($("#rsSrc").value); if (!s) { RS.msg = "Use a plain https link with no login in it."; render(); } else rsEdit(u => { u.sources[id] = rsUniq([...(u.sources[id] || []), s]); }); break; }
    case "delsrc": rsEdit(u => { u.sources[id].splice(+el.dataset.n, 1); if (!u.sources[id].length) delete u.sources[id]; }); break;
    case "addwho": { const m = rsOne($("#rsWho").value); if (m) rsEdit(u => { u.participants[id] = rsUniq([...(u.participants[id] || []), m]); }); break; }
  }
});
document.addEventListener("input", e => { if (e.target.id === "rsQ") { RS.f.q = e.target.value.slice(0, 80); $("#rsRows").innerHTML = rsRows(); $("#rsClear").style.display = rsFiltered() ? "" : "none"; } });
document.addEventListener("change", e => {
  if (e.target.dataset?.rsf) { RS.f[e.target.dataset.rsf] = e.target.value; render(); }
  else if (e.target.dataset?.rsp) { const p = e.target.dataset.rsp, on = e.target.checked; rsEdit(u => { const a = new Set(u.participants[e.target.dataset.id] || []); on ? a.add(p) : a.delete(p); if (a.size) u.participants[e.target.dataset.id] = [...a]; else delete u.participants[e.target.dataset.id]; }); }
});
