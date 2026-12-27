// ---------------- Ringside (browser edition) ----------------
// A private research archive. The catalog is never part of this page: you import your own ringside.json,
// it is checked, and it stays in this browser. Same file format and rules as the Android app (Ringside.kt).
const rsBlankFilter = () => ({ q: "", list: "", group: "", collection: "", fav: false, platform: "", coverage: "" });
const rsFiltered = () => Object.values(RS.f).some(Boolean);
const RS = {
  data: null, before: store.get("av.ringside.before", null), tab: "people", open: null, pending: null, msg: "", back: null,
  // Each tab keeps its own search and filters, so a name typed in People never hides your footage.
  fs: {}, get f(){ return this.fs[this.tab] ||= rsBlankFilter(); }
};
const RS_MAX = 5 * 1024 * 1024, RS_PID = /^P[1-9]\d{0,6}$/, RS_VID = /^V[1-9]\d{0,6}$/;
const rsBlankUser = () => ({ favorites: [], shortlist: [], notes: {}, media: {}, participants: {}, sources: {} });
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
  u.media = each(o.media, v => (Array.isArray(v) ? v : []).filter(m => rsIsObj(m) && /^(content:\/\/|jellyfin:\/\/video\/[A-Za-z0-9-]{1,64}$)/.test(m.uri)).map(m => ({ uri: m.uri, name: String(m.name || "") })));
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
    media: lists(a.media, b.media, m => m.uri), participants: lists(a.participants, b.participants, x => x), sources: lists(a.sources, b.sources, x => x) };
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
    media: lists(a.media, b.media, m => m.uri), participants: lists(a.participants, b.participants, x => x), sources: lists(a.sources, b.sources, x => x) };
}
/** Takes an import back: the catalog returns to the copy, and only what the import itself added to your side is removed.
    Copies made by 0.24.0 don't list that, so then everything of yours is kept. */
const rsUndo = (copy, now) => ({ catalog: copy.catalog, user: copy.added ? rsUserMinus(now, rsReadUser(copy.added)) : now });
/** "" is everything. "people" is your favorites and "footage" your shortlist, with only the notes and links on those records. */
function rsExport(part){
  const { catalog: c, user: u } = rsNow(), s = new Set(part === "people" ? u.favorites : u.shortlist), pick = m => Object.fromEntries(Object.entries(m).filter(([k]) => s.has(k)));
  const d = !part ? { catalog: c, user: u } : part === "people" ? { catalog: { ...c, people: c.people.filter(p => s.has(p.id)), videos: [] }, user: { ...rsBlankUser(), favorites: u.favorites, notes: pick(u.notes) } }
    : { catalog: { ...c, people: [], videos: c.videos.filter(v => s.has(v.id)) }, user: { ...rsBlankUser(), shortlist: u.shortlist, notes: pick(u.notes), media: pick(u.media), participants: pick(u.participants), sources: pick(u.sources) } };
  return { format: "audioverse-ringside", formatVersion: 1, part: part || "all", ...d };
}
/** The whole state is one value, so a save lands completely or not at all. */
function rsWrite(d){ try { localStorage.setItem("av.ringside", JSON.stringify(d)); RS.data = d; return true; } catch { RS.msg = "Couldn't save: this browser's storage is full or turned off."; return false; } }
const rsEdit = f => { const u = structuredClone(rsNow().user); f(u); rsWrite({ catalog: rsNow().catalog, user: u }); render(); };
{ const d = store.get("av.ringside", null); if (d) { const r = rsRead(JSON.stringify({ format: "audioverse-ringside", ...d })); if (r.catalog) RS.data = { catalog: r.catalog, user: r.user }; else RS.msg = "The saved catalog couldn't be read. Import your file again."; } }

function rsHit(q, id, ...fields){
  const f = rsFold(q); if (!f) return true; if (/^[pv]\d+$/.test(f)) return id.toLowerCase() === f;
  const hay = rsFold(fields.join(" | ")); return hay.includes(f) || f.split(/\s+/).every(w => hay.includes(w));
}
const rsPeople = (q = RS.f.q, all = false) => rsNow().catalog.people.filter(p => (all || ((!RS.f.list || p.list === RS.f.list) && (!RS.f.group || p.group === RS.f.group) && (!RS.f.collection || p.collection === RS.f.collection) && (!RS.f.fav || rsNow().user.favorites.includes(p.id)))) && rsHit(q, p.id, p.name, p.alias));
const rsVideos = () => rsNow().catalog.videos.filter(v => (RS.tab !== "shortlist" || rsNow().user.shortlist.includes(v.id)) && (!RS.f.platform || v.platform === RS.f.platform) && (!RS.f.coverage || rsCoverage(v) === RS.f.coverage) && rsHit(RS.f.q, v.id, v.name, v.show));
function rsSuggest(v){ const n = s => " " + rsFold(s).replace(/[^\p{L}\p{N}]+/gu, " ").trim() + " ", t = n(v.name);
  return rsNow().catalog.people.filter(p => [p.name, ...rsAliases(p)].some(x => n(x).length > 4 && t.includes(n(x)))); }

// ---- screens. Everything from a file is escaped; links are checked again before they are drawn.
const rsLink = (n, u) => rsSafe(u) ? `<a class="chip" target="_blank" rel="noopener noreferrer" href="${esc(rsSafe(u))}" style="text-decoration:none;color:var(--a)">${esc(n)} ↗</a>` : "";
const rsFact = (l, v) => v ? `<div><span class="mut">${esc(l)}</span> ${esc(v)}</div>` : "";
const rsHead = t => `<h3 style="margin:16px 0 4px;font-size:15px">${esc(t)}</h3>`;
function rsRows(){
  const ppl = RS.tab === "people", rows = ppl ? rsPeople() : rsVideos(), on = new Set(ppl ? rsNow().user.favorites : rsNow().user.shortlist);
  return `<div class="mut" role="status">${rows.length} shown${ppl ? "" : " · sizes are estimates"}</div><div class="list">` + (rows.map(r => `<div class="item"><button class="link grow" style="text-align:left;min-width:0" data-rs="open" data-id="${r.id}"><div class="t" style="color:var(--t);white-space:normal">${esc(r.name)}</div><div class="d" style="white-space:normal">${esc([r.id, ...(ppl ? [r.alias, r.group] : [r.show, r.date, rsCoverage(r)])].filter(Boolean).join(" · "))}</div></button>
    <button class="icon" data-rs="${ppl ? "fav" : "short"}" data-id="${r.id}" aria-pressed="${on.has(r.id)}" aria-label="${ppl ? "Favorite" : "Shortlist"} ${esc(r.name)}">${on.has(r.id) ? (ppl ? "★" : "✓") : (ppl ? "☆" : "+")}</button></div>`).join("") || `<p class="mut">${RS.tab === "shortlist" && !on.size ? "Tap + on a match to shortlist it." : "Nothing matches your search and filters."}</p>`) + "</div>";
}
function rsPick(key, label, vals){ vals = rsUniq(vals.filter(Boolean)); return vals.length ? `<select data-rsf="${key}" aria-label="${label}" style="background:var(--s);border:1px solid var(--l);border-radius:10px;padding:7px"><option value="">Any ${label.toLowerCase()}</option>${vals.map(v => `<option ${RS.f[key] === v ? "selected" : ""}>${esc(v)}</option>`).join("")}</select>` : ""; }
function rsNote(id){ return rsHead("My note") + `<textarea id="rsNote" maxlength="4000" placeholder="Saved in this browser only">${esc(rsNow().user.notes[id] || "")}</textarea><div><button data-rs="note" data-id="${id}">Save note</button></div>`; }
VIEWS.ringside = function(){
  const { catalog: c, user: u } = rsNow(), msg = RS.msg ? `<div class="card" role="status">${esc(RS.msg)} <button class="link" data-rs="okmsg">OK</button></div>` : "";
  const p = c.people.find(x => x.id === RS.open), v = c.videos.find(x => x.id === RS.open), back = `<button class="link" data-rs="back" id="rsBack">‹ Ringside</button>`;
  if (p) return back + `<h2>${esc(p.name)}</h2>` + msg + rsFact("ID", p.id) + rsFact("Also known as", rsAliases(p).join(", ")) + rsFact("Group", p.group) + rsFact("List", p.list) + rsFact("Collection", p.collection) + rsFact("Catalog note", p.note) +
    `<p class="mut">Groups, lists and collections are editorial choices, not verified facts about a person.</p><button class="pri" data-rs="fav" data-id="${p.id}">${u.favorites.includes(p.id) ? "★ Favorite" : "☆ Add to favorites"}</button>` +
    (rsSafe(p.reference) ? rsHead("Source") + rsLink("Source", p.reference) : "") + rsUniq([p.name, ...rsAliases(p)]).map(n => rsHead(`Search for “${n}”`) + `<div class="chips">${rsSearchLinks(n).map(l => rsLink(...l)).join("")}</div>`).join("") +
    (() => { const m = c.videos.filter(x => (u.participants[x.id] || []).includes(p.id)); return m.length ? rsHead("Matches you've confirmed") + m.map(x => `<div><button class="link" data-rs="open" data-id="${x.id}">${esc(x.name)}</button></div>`).join("") : ""; })() + rsNote(p.id);
  if (v) { const ids = u.participants[v.id] || [], who = rsUniq([...rsSuggest(v), ...c.people.filter(x => ids.includes(x.id))]);
    return back + `<h2>${esc(v.name)}</h2>` + msg + rsFact("ID", v.id) + rsFact("Show", v.show) + rsFact(rsDateKind(v.date || ""), v.date) + rsFact("Coverage", rsCoverage(v)) + rsFact("Listed as", v.type) + `<p class="mut">${esc(rsEstimate(Number(v.min)))}</p>
    <button class="pri" data-rs="short" data-id="${v.id}">${u.shortlist.includes(v.id) ? "✓ On your shortlist" : "+ Shortlist"}</button>` + rsHead("Watch") + `<div class="chips">${rsLink(v.platform || "Open link", v.url)}${(u.sources[v.id] || []).map((s, i) => rsLink(new URL(s).hostname, s) + `<button class="icon" data-rs="delsrc" data-id="${v.id}" data-n="${i}" aria-label="Remove source">✕</button>`).join("")}</div>
    ${(u.media[v.id] || []).map(m => `<div class="mut">Linked file: ${esc(m.name)} (plays in the Android app)</div>`).join("")}
    <div class="row"><input type="text" id="rsSrc" placeholder="Another https:// source for this match" style="flex:1"><button data-rs="addsrc" data-id="${v.id}">Add</button></div>` +
    rsHead("People in this match") + `<p class="mut">Suggested from the title. Tick only the ones you've checked.</p>` + (who.map(x => `<label style="display:block;padding:4px 0"><input type="checkbox" data-rsp="${x.id}" data-id="${v.id}" ${ids.includes(x.id) ? "checked" : ""}> ${esc(x.name)} <span class="mut">${x.id}</span></label>`).join("") || `<p class="mut">No names recognised.</p>`) +
    `<div class="row"><input type="text" id="rsWho" placeholder="Add by name or ID" style="flex:1"><button data-rs="addwho" data-id="${v.id}">Add</button></div>` + rsNote(v.id); }
  const empty = !c.people.length && !c.videos.length;
  return `<div class="row"><div style="flex:1 1 240px"><h2>Ringside</h2><div class="sub">${empty ? "Your private wrestling archive" : `${c.people.length} people · ${c.videos.length} video leads · catalog ${esc(c.version)}`}</div></div>
    ${empty ? "" : `<button data-rs="import">Import</button><button data-rs="export">Export</button>`}${RS.before ? `<button data-rs="undo">Undo last import</button>` : ""}</div>` + msg +
    (empty ? `<div class="card"><b>Add your catalog</b><p class="mut">Pick your ringside.json file once. It's checked first, then kept in this browser and works offline. Nothing is uploaded.</p><button class="pri" data-rs="import">Import ringside.json</button></div>` :
    `<div class="chips">${[["people", "People"], ["footage", "Footage"], ["shortlist", "Shortlist " + u.shortlist.length]].map(([k, l]) => `<button class="chip ${RS.tab === k ? "on" : ""}" data-rs="tab" data-k="${k}">${l}</button>`).join("")}</div>
    <input type="search" id="rsQ" value="${esc(RS.f.q)}" placeholder="${RS.tab === "people" ? "Name, alias or ID" : "Match, show or ID"}" aria-label="Search Ringside">
    <div class="row" style="margin:8px 0">${RS.tab === "people" ? rsPick("list", "List", c.people.map(x => x.list)) + rsPick("group", "Group", c.people.map(x => x.group)) + rsPick("collection", "Collection", c.people.map(x => x.collection)) + `<button data-rs="favonly" aria-pressed="${RS.f.fav}">${RS.f.fav ? "★ Favorites only" : "☆ Favorites"}</button>` : rsPick("platform", "Site", c.videos.map(x => x.platform)) + rsPick("coverage", "Coverage", ["Full match", "Edit", "Clip", "Coverage unknown"])}<button id="rsClear" data-rs="clear" style="${rsFiltered() ? "" : "display:none"}">✕ Clear filters</button></div>
    <div id="rsRows">${rsRows()}</div>`);
};

function rsPreview(i){
  const d = rsNow(), canon = o => Array.isArray(o) ? "[" + o.map(canon) + "]" : rsIsObj(o) ? "{" + Object.keys(o).sort().map(k => JSON.stringify(k) + ":" + canon(o[k])) + "}" : JSON.stringify(o);
  if (i.bad) return modal(`<b>Can't import this file</b><div class="list">${i.bad.slice(0, 8).map(b => `<div>• ${esc(b)}</div>`).join("")}${i.bad.length > 8 ? `<div>…and ${i.bad.length - 8} more</div>` : ""}</div><p class="mut">Nothing was changed.</p><div class="row"><button data-rs="cancel">OK</button></div>`);
  RS.pending = i; const n = rsApply(i, d), adds = n.user.shortlist.length - d.user.shortlist.length;
  const cnt = k => { const m = new Map(d.catalog[k].map(r => [r.id, canon(r)])); return [n.catalog[k].filter(r => !m.has(r.id)).length, n.catalog[k].filter(r => m.has(r.id) && m.get(r.id) !== canon(r)).length]; };
  const [pn, pc] = cnt("people"), [vn, vc] = cnt("videos");
  modal(`<b>Import this file?</b><div>${i.selected ? `<p>Footage export: ${i.selected.length} of ${i.total} selected, ${adds} new for your shortlist</p>` : `<p>${i.part ? (i.part === "people" ? `People list: ${i.catalog.people.length} people` : `Footage list: ${i.catalog.videos.length} video leads`) + ". Nothing outside it changes." : `Catalog ${esc(i.catalog.version)}: ${i.catalog.people.length} people, ${i.catalog.videos.length} video leads`}</p><div>People: ${pn} new, ${pc} updated</div><div>Videos: ${vn} new, ${vc} updated</div>${adds ? `<div>Shortlist: ${adds} added</div>` : ""}`}</div>
    <p class="mut">Your favorites, shortlist, notes and links are never removed.</p><div class="row"><button class="pri" data-rs="confirm">Import</button><button data-rs="cancel">Cancel</button></div>`);
}
document.body.insertAdjacentHTML("beforeend", '<input type="file" id="rsInput" accept=".json,application/json" hidden>');
$("#rsInput").onchange = async e => { const f = e.target.files[0]; e.target.value = ""; if (!f) return; rsPreview(f.size > RS_MAX ? { bad: ["The file is larger than 5 MB"] } : rsRead(await f.text())); };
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
    case "undo": if (RS.before && rsWrite(rsUndo(RS.before, rsNow().user))) { RS.before = null; try { localStorage.removeItem("av.ringside.before"); } catch {} RS.open = null; RS.msg = "The last import was undone. Your own notes, favorites and links were kept."; } render(); break;
    case "export": { const u = rsNow().user, row = (part, label, n) => `<div><button data-rs="save" data-part="${part}" ${n === 0 ? "disabled" : ""}>${label}</button></div>`;
      modal(`<b>Export</b><div style="margin:12px 0;display:grid;gap:8px;justify-items:start">${row("", "Complete database")}${row("people", `Selected people (${u.favorites.length} favorite${u.favorites.length === 1 ? "" : "s"})`, u.favorites.length)}${row("footage", `Selected footage (${u.shortlist.length} shortlisted)`, u.shortlist.length)}</div><p class="mut">Each file includes your notes on what's in it. Treat it as private. AudioVerse can import all three.</p><div class="row"><button data-rs="cancel">Cancel</button></div>`); break; }
    case "save": { const part = el.dataset.part, a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([JSON.stringify(rsExport(part), null, 2)], { type: "application/json" })); a.download = `ringside-${part || "complete"}.json`; a.click(); modal(""); setTimeout(() => URL.revokeObjectURL(a.href), 5000); break; }
    case "tab": RS.tab = el.dataset.k; render(); break;
    case "clear": RS.fs[RS.tab] = rsBlankFilter(); render(); $("#rsQ")?.focus(); break;
    case "favonly": RS.f.fav = !RS.f.fav; render(); break;
    case "open": RS.back = RS.open ? RS.back : id; RS.open = id; render(); $("#main").scrollTop = 0; $("#rsBack")?.focus(); break;
    case "back": RS.open = null; render(); document.querySelector(`[data-rs=open][data-id="${RS.back}"]`)?.focus(); break;
    case "okmsg": RS.msg = ""; render(); break;
    case "fav": rsEdit(u => { u.favorites = flip(u.favorites, id); }); break;
    case "short": rsEdit(u => { u.shortlist = flip(u.shortlist, id); }); break;
    case "note": { const t = $("#rsNote").value.trim(); RS.msg = "Note saved."; rsEdit(u => { if (t) u.notes[id] = t; else delete u.notes[id]; }); break; }
    case "addsrc": { const s = rsSafe($("#rsSrc").value); if (!s) { RS.msg = "Use a plain https link with no login in it."; render(); } else rsEdit(u => { u.sources[id] = rsUniq([...(u.sources[id] || []), s]); }); break; }
    case "delsrc": rsEdit(u => { u.sources[id].splice(+el.dataset.n, 1); if (!u.sources[id].length) delete u.sources[id]; }); break;
    case "addwho": { const q = $("#rsWho").value, m = q.trim() ? rsPeople(q, true) : []; if (m.length !== 1) { RS.msg = m.length ? `${m.length} people match. Type more of the name or use the ID.` : "Nobody matches that."; render(); } else rsEdit(u => { u.participants[id] = rsUniq([...(u.participants[id] || []), m[0].id]); }); break; }
  }
});
document.addEventListener("input", e => { if (e.target.id === "rsQ") { RS.f.q = e.target.value.slice(0, 80); $("#rsRows").innerHTML = rsRows(); $("#rsClear").style.display = rsFiltered() ? "" : "none"; } });
document.addEventListener("change", e => {
  if (e.target.dataset?.rsf) { RS.f[e.target.dataset.rsf] = e.target.value; render(); }
  else if (e.target.dataset?.rsp) { const p = e.target.dataset.rsp, on = e.target.checked; rsEdit(u => { const a = new Set(u.participants[e.target.dataset.id] || []); on ? a.add(p) : a.delete(p); if (a.size) u.participants[e.target.dataset.id] = [...a]; else delete u.participants[e.target.dataset.id]; }); }
});
