// ---------------- Bookshelf (browser edition) ----------------
// EPUB and PDF files from folders you pick. Everything is read in this tab: covers, titles and
// your place in each book are kept in this browser only. Book scripts never run; the reader has no network.
const BOOK_EXT = new Set(["epub", "pdf"]);
const BK = {
  list: [], folders: [], scanning: "", needsReconnect: false,
  filter: "all", groupMode: "", group: null, q: "", details: null, selecting: false, sel: new Set(),
  state: store.get("av.books.state", {}), shelves: store.get("av.books.shelves", []), meta: {}
};
const bkKey = b => b.path + "|" + b.size;
const bkState = b => BK.state[bkKey(b)] || (BK.state[bkKey(b)] = { pos: "", prog: 0, last: 0, fav: false, shelves: [] });
const bkSave = () => store.set("av.books.state", BK.state);
const prettyName = n => n.replace(/\.[^.]+$/, "").replace(/[_]+/g, " ").replace(/\s+-\s+/g, " ").replace(/-/g, " ").replace(/\s+/g, " ").trim();

// ---- ZIP (EPUB) reader: central directory + DecompressionStream, size-capped against zip bombs
async function openZip(file){
  const size = file.size, tailLen = Math.min(size, 65557);
  const tail = new DataView(await file.slice(size - tailLen).arrayBuffer());
  let eocd = -1; for (let i = tailLen - 22; i >= 0; i--) if (tail.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  if (eocd < 0) throw new Error("not a zip");
  const count = tail.getUint16(eocd + 10, true), cdSize = tail.getUint32(eocd + 12, true), cdOff = tail.getUint32(eocd + 16, true);
  const cd = new DataView(await file.slice(cdOff, cdOff + cdSize).arrayBuffer()), entries = new Map(), dec = new TextDecoder();
  for (let k = 0, p = 0; k < count && p + 46 <= cd.byteLength; k++) {
    if (cd.getUint32(p, true) !== 0x02014b50) break;
    const nlen = cd.getUint16(p + 28, true), xlen = cd.getUint16(p + 30, true), clen = cd.getUint16(p + 32, true);
    entries.set(dec.decode(new Uint8Array(cd.buffer, cd.byteOffset + p + 46, nlen)),
      { method: cd.getUint16(p + 10, true), csize: cd.getUint32(p + 20, true), off: cd.getUint32(p + 42, true) });
    p += 46 + nlen + xlen + clen;
  }
  const LIMIT = 80 << 20;
  async function read(name){
    const e = entries.get(name); if (!e) return null;
    const h = new DataView(await file.slice(e.off, e.off + 30).arrayBuffer()); if (h.getUint32(0, true) !== 0x04034b50) return null;
    const start = e.off + 30 + h.getUint16(26, true) + h.getUint16(28, true), raw = file.slice(start, start + e.csize);
    if (e.method === 0) return new Uint8Array(await raw.arrayBuffer());
    if (e.method !== 8) return null;
    const rd = raw.stream().pipeThrough(new DecompressionStream("deflate-raw")).getReader(), parts = []; let n = 0;
    for (;;) { const { done, value } = await rd.read(); if (done) break; n += value.length; if (n > LIMIT) { rd.cancel(); return null; } parts.push(value); }
    const out = new Uint8Array(n); let o = 0; parts.forEach(p => { out.set(p, o); o += p.length; }); return out;
  }
  return { entries, read, text: async n => { const b = await read(n); return b ? new TextDecoder().decode(b) : null; } };
}

function normPath(p){
  const out = []; for (const s of p.split("/")) { if (s === "..") out.pop(); else if (s && s !== ".") out.push(s); } return out.join("/");
}
const dirOf = p => p.includes("/") ? p.slice(0, p.lastIndexOf("/") + 1) : "";
const safeDecode = s => { try { return decodeURIComponent(s); } catch { return s; } };
const byTag = (d, t) => [...d.getElementsByTagNameNS("*", t)];
function parseXml(text, type = "application/xml"){
  if (text == null) return null; const d = new DOMParser().parseFromString(text, type);
  return d.getElementsByTagName("parsererror").length ? null : d;
}

async function epubInfo(zip){
  const cont = parseXml(await zip.text("META-INF/container.xml"));
  const opfPath = cont && byTag(cont, "rootfile")[0]?.getAttribute("full-path"); if (!opfPath) return null;
  const opf = parseXml(await zip.text(opfPath)); if (!opf) return null;
  const base = dirOf(opfPath), items = new Map();
  byTag(opf, "item").forEach(it => items.set(it.getAttribute("id"), { href: normPath(base + safeDecode((it.getAttribute("href") || "").split("#")[0])), type: it.getAttribute("media-type") || "", props: it.getAttribute("properties") || "" }));
  const all = [...items.values()];
  let cover = all.find(i => /\bcover-image\b/.test(i.props))?.href;
  if (!cover) { const m = byTag(opf, "meta").find(m => m.getAttribute("name") === "cover"); const c = m && items.get(m.getAttribute("content")); if (c && c.type.startsWith("image")) cover = c.href; }
  if (!cover) cover = all.find(i => i.type.startsWith("image") && /cover/i.test(i.href))?.href;
  const spine = byTag(opf, "itemref").filter(r => r.getAttribute("linear") !== "no").map(r => items.get(r.getAttribute("idref"))?.href).filter(Boolean);
  const toc = {};
  const nav = all.find(i => /\bnav\b/.test(i.props));
  const navDoc = nav && parseXml(await zip.text(nav.href), "application/xhtml+xml");
  if (navDoc) byTag(navDoc, "a").forEach(a => { const h = a.getAttribute("href"); if (!h) return; const p = normPath(dirOf(nav.href) + safeDecode(h.split("#")[0])); if (p && !toc[p]) toc[p] = a.textContent.trim().replace(/\s+/g, " "); });
  else { const ncx = all.find(i => i.type === "application/x-dtbncx+xml"); const nd = ncx && parseXml(await zip.text(ncx.href));
    if (nd) byTag(nd, "navPoint").forEach(np => { const src = byTag(np, "content")[0]?.getAttribute("src"); const lab = byTag(np, "text")[0]?.textContent.trim();
      if (src && lab) { const p = normPath(dirOf(ncx.href) + safeDecode(src.split("#")[0])); if (!toc[p]) toc[p] = lab; } }); }
  return { title: byTag(opf, "title")[0]?.textContent.trim() || "", author: byTag(opf, "creator")[0]?.textContent.trim() || "", cover, spine, toc };
}

// ---- pdf.js (bundled in this page, loaded on first use; PDF scripts and eval are off)
let pdfjsP = null;
function pdfjs(){
  return pdfjsP ||= (async () => {
    const mk = id => URL.createObjectURL(new Blob([document.getElementById(id).textContent], { type: "text/javascript" }));
    const lib = await import(mk("pdfjs-main")); lib.GlobalWorkerOptions.workerSrc = mk("pdfjs-worker"); return lib;
  })();
}
async function openPdf(file){
  const lib = await pdfjs();
  return lib.getDocument({ data: new Uint8Array(await file.arrayBuffer()), isEvalSupported: false, enableXfa: false, useWasm: false, disableAutoFetch: true, stopAtErrors: false }).promise;
}
async function renderPdfPage(pdf, n, canvas, cssW, cssH){
  const page = await pdf.getPage(n), v1 = page.getViewport({ scale: 1 });
  const scale = Math.min(cssW / v1.width, cssH / v1.height), dpr = Math.min(3, window.devicePixelRatio || 1), vp = page.getViewport({ scale: scale * dpr });
  canvas.width = Math.floor(vp.width); canvas.height = Math.floor(vp.height);
  canvas.style.width = Math.floor(vp.width / dpr) + "px"; canvas.style.height = Math.floor(vp.height / dpr) + "px";
  const ctx = canvas.getContext("2d"); ctx.fillStyle = "#fff"; ctx.fillRect(0, 0, canvas.width, canvas.height);
  const task = page.render({ canvas, canvasContext: ctx, viewport: vp }); canvas._task = task; await task.promise;
}

// ---- covers + metadata (cached in IndexedDB as small JPEGs)
const thumb = (src, w = 240) => { const c = document.createElement("canvas"); const h = Math.round(w * src.height / Math.max(1, src.width)); c.width = w; c.height = Math.min(h, w * 2);
  const g = c.getContext("2d"); g.fillStyle = "#fff"; g.fillRect(0, 0, c.width, c.height); g.drawImage(src, 0, 0, c.width, h); return c.toDataURL("image/jpeg", .8); };
async function describe(b){
  const id = b.path + "|" + b.size + "|" + b.file.lastModified;
  if (BK.meta[id]) return BK.meta[id];
  let m; try { m = await idb.get("bookmeta:" + id); } catch {}
  if (m) return BK.meta[id] = m;
  m = { title: "", author: "", cover: "", pages: 0 };
  try {
    if (b.format === "epub") {
      const z = await openZip(b.file), info = await epubInfo(z);
      if (info) { m.title = info.title; m.author = info.author; m.pages = info.spine.length;
        if (info.cover) { const bytes = await z.read(info.cover); if (bytes) { const bmp = await createImageBitmap(new Blob([bytes])); m.cover = thumb(bmp); bmp.close?.(); } } }
    } else if (b.size < 150 << 20) {
      const pdf = await openPdf(b.file); m.pages = pdf.numPages;
      try { const md = await pdf.getMetadata(); m.title = (md.info?.Title || "").trim(); m.author = (md.info?.Author || "").trim(); } catch {}
      const c = document.createElement("canvas"); await renderPdfPage(pdf, 1, c, 240, 480); m.cover = thumb(c); pdf.destroy();
    }
  } catch { /* damaged, protected or too large: generated cover */ }
  if (/^(untitled|microsoft word|document\d*)/i.test(m.title)) m.title = "";
  BK.meta[id] = m; try { await idb.set("bookmeta:" + id, m); } catch {}
  return m;
}
let describing = false;
async function describeAll(){
  if (describing) return; describing = true;
  try { let n = 0; for (const b of BK.list) { if (b.described) continue; const m = await describe(b); Object.assign(b, { title: m.title || b.title, author: m.author, cover: m.cover, pages: m.pages, described: true });
    if (++n % 6 === 0 && S.tab === "books") render(); } } finally { describing = false; }
  if (S.tab === "books") render();
}

// ---- folders
function bookFromFile(file, path){
  const parts = path.split("/"), name = parts.pop();
  return { path, file, size: file.size, format: name.split(".").pop().toLowerCase(), title: prettyName(name), author: "", cover: "", pages: 0, folder: parts.join("/") || "(top)", described: false };
}
async function bookAddFolder(){
  if (!window.showDirectoryPicker) return $("#bookDirInput").click();
  try { const dir = await showDirectoryPicker({ mode: "read", id: "audioverse-books" });
    let saved = []; try { saved = (await idb.get("bookFolders")) || []; } catch {} saved.push(dir); try { await idb.set("bookFolders", saved); } catch {}
    await bookRescan(true); } catch { /* cancelled */ }
}
async function bookRemoveFolder(i){
  let saved = []; try { saved = (await idb.get("bookFolders")) || []; } catch {}
  saved.splice(i, 1); try { await idb.set("bookFolders", saved); } catch {} await bookRescan(false);
}
async function bookRescan(withPrompt){
  let handles = []; try { handles = (await idb.get("bookFolders")) || []; } catch {}
  const ok = [];
  for (const h of handles) { let p = await h.queryPermission?.({ mode: "read" }); if (p !== "granted" && withPrompt) p = await h.requestPermission?.({ mode: "read" }); if (p === "granted") ok.push(h); }
  BK.folders = handles.map(h => h.name); BK.needsReconnect = ok.length < handles.length;
  const list = [];
  for (const dir of ok) { let n = 0;
    for await (const [h, path] of walkHandle(dir, dir.name + "/")) {
      if (!BOOK_EXT.has(path.split(".").pop().toLowerCase())) continue;
      if (++n % 25 === 0) { BK.scanning = `Scanning ${dir.name} · ${n} books`; if (S.tab === "books") render(); }
      list.push(bookFromFile(await h.getFile(), path)); if (list.length >= 20000) break;
    } }
  BK.list = list.sort((a, b) => a.title.localeCompare(b.title)); BK.scanning = ""; if (S.tab === "books") render(); describeAll();
}
function booksPicked(files){
  for (const f of files) { const path = f.webkitRelativePath || f.name; if (BOOK_EXT.has(path.split(".").pop().toLowerCase()) && !BK.list.some(b => b.path === path && b.size === f.size)) BK.list.push(bookFromFile(f, path)); }
  BK.list.sort((a, b) => a.title.localeCompare(b.title)); render(); describeAll();
}

// ---- library view
const COVER_HUES = ["#7A2E3A", "#2E4A7A", "#2E7A5A", "#7A5A2E", "#5A2E7A", "#2E6A7A"];
function coverHtml(b){
  if (b.cover) return `<img src="${b.cover}" alt="" loading="lazy">`;
  let h = 0; for (const ch of b.title) h = (h * 31 + ch.charCodeAt(0)) | 0;
  return `<div class="gen" style="background:linear-gradient(${COVER_HUES[Math.abs(h) % 6]},${COVER_HUES[Math.abs(h) % 6]}b0)">${esc(b.title)}</div>`;
}
function bookCard(b, i){
  const st = bkState(b);
  const picked = BK.selecting && BK.sel.has(bkKey(b));
  return `<div class="bk ${picked ? "picked" : ""}" data-bk="details" data-i="${i}" title="${esc(b.title)}"><div class="cv">${coverHtml(b)}<span class="fmt">${b.format.toUpperCase()}</span>${st.fav ? '<span class="fav">★</span>' : ""}${BK.selecting ? `<span class="tick">${picked ? "✓" : ""}</span>` : ""}</div>
    ${st.prog > 0 ? `<div class="pb"><i style="width:${Math.max(2, st.prog * 100)}%;${st.prog >= .99 ? "background:#7BD88F" : ""}"></i></div>` : ""}
    <div class="bt">${esc(b.title)}</div>${b.author ? `<div class="ba">${esc(b.author)}</div>` : ""}</div>`;
}
function bookKeys(b){
  if (BK.groupMode === "folder") return [b.folder];
  if (BK.groupMode === "author") return [b.author || "Unknown author"];
  if (BK.groupMode === "shelf") { const s = bkState(b).shelves; return s.length ? s : ["(not on a shelf)"]; }
  return [];
}
VIEWS.books = function(){
  const q = BK.q.trim().toLowerCase();
  const base = BK.list.filter(b => { const st = bkState(b);
    return (BK.filter === "epub" ? b.format === "epub" : BK.filter === "pdf" ? b.format === "pdf" : BK.filter === "fav" ? st.fav : BK.filter === "done" ? st.prog >= .99 : true) &&
      (!q || (b.title + " " + b.author + " " + b.folder).toLowerCase().includes(q)); });
  let body;
  if (BK.groupMode && BK.group == null) {
    const g = {}; base.forEach(b => bookKeys(b).forEach(k => (g[k] ||= []).push(b)));
    BK.groupNames = Object.keys(g).sort((a, b) => a.localeCompare(b));
    body = BK.groupNames.map((k, i) => `<div class="item" data-bk="group" data-i="${i}"><div class="minis">${g[k].slice(0, 3).map(b => `<div class="cv mini">${coverHtml(b)}</div>`).join("")}</div>
      <div class="grow"><div class="t">${esc(k)}</div><div class="d">${g[k].length} ${g[k].length === 1 ? "book" : "books"}</div></div><span class="mut">›</span></div>`).join("") || '<div class="mut">Nothing here.</div>';
  } else {
    const shown = BK.groupMode ? base.filter(b => bookKeys(b).includes(BK.group)) : base; BK.shown = shown;
    body = `<div class="bgrid">${shown.slice(0, 2000).map((b, i) => bookCard(b, i)).join("")}</div>` + (shown.length ? "" : `<div class="mut">${BK.list.length ? "Nothing here." : ""}</div>`);
  }
  const cont = BK.list.filter(b => { const s = bkState(b); return s.last && s.prog < .99; }).sort((a, b) => bkState(b).last - bkState(a).last).slice(0, 12); BK.cont = cont;
  const ne = BK.list.filter(b => b.format === "epub").length;
  return `<div class="row"><div class="grow"><h2>Bookshelf</h2><div class="sub ${BK.scanning ? "amber" : ""}">${esc(BK.scanning || `${BK.list.length} books · ${ne} EPUB · ${BK.list.length - ne} PDF`)}</div></div>
      ${BK.list.length ? `<button data-bk="selmode" class="${BK.selecting ? "pri" : ""}">${BK.selecting ? "Done" : "Select"}</button>` : ""}<button data-bk="open">Open a book</button><button data-bk="add">+ Add books folder</button><button data-bk="folders">Folders</button></div>
    ${BK.selecting ? `<div class="card selbar"><b>${BK.sel.size} selected</b><span class="mut" style="font-size:12px">Tap covers to pick books</span><span class="grow"></span>
      <button data-bk="selall">Select all shown</button><button data-bk="selnone">Clear</button>
      <button class="pri" data-bk="bulkshelf" ${BK.sel.size ? "" : "disabled"}>Shelves…</button><button data-bk="bulkfav" ${BK.sel.size ? "" : "disabled"}>★ Favorite</button><button data-bk="bulkdone" ${BK.sel.size ? "" : "disabled"}>Mark finished</button></div>` : ""}
    ${BK.needsReconnect ? '<div class="card">Your book folders need permission again in this browser session. <button class="pri" data-bk="reconnect">Reconnect</button></div>' : ""}
    ${!BK.list.length && !BK.scanning ? `<div class="card"><b>Your EPUBs and PDFs, as a bookshelf</b><div class="mut" style="font-size:13px;margin:6px 0">Pick the folders that hold your books and magazines (Documents, Downloads, an external drive). Covers are read here in the browser; your files never leave this computer.</div><button class="pri" data-bk="add">Add a books folder</button></div>` : ""}
    <input type="search" id="bookQ" placeholder="Search title, author, folder" value="${esc(BK.q)}">
    <div class="chips">${[["all", "All"], ["epub", "EPUB"], ["pdf", "PDF · Magazines"], ["fav", "★ Favorites"], ["done", "Finished"]].map(([k, l]) => `<span class="chip ${BK.filter === k ? "on" : ""}" data-bk="filter" data-k="${k}">${l}</span>`).join("")}</div>
    <div class="chips">${[["", "Covers"], ["folder", "Folders"], ["author", "Authors"], ["shelf", "Shelves"]].map(([k, l]) => `<span class="chip ${BK.groupMode === k ? "on" : ""}" data-bk="gmode" data-k="${k}">${l}</span>`).join("")}</div>
    ${cont.length && !BK.groupMode && BK.filter === "all" && !q && !BK.selecting ? `<h3>Continue reading</h3><div class="bgrid crow">${cont.map((b, i) => bookCard(b, i).replace('data-bk="details"', 'data-bk="cont"')).join("")}</div><h3>All books</h3>` : ""}
    ${BK.group != null ? `<div class="row"><button class="link" data-bk="ungroup">‹ Back</button><b>${esc(BK.group)}</b></div>` : ""}
    ${body}`;
};

function bookModal(b){
  const st = bkState(b); BK.details = b;
  modal(`<div class="row" style="align-items:flex-start;gap:14px"><div class="cv" style="width:110px;flex:none">${coverHtml(b)}</div>
      <div class="grow"><h3 style="margin:0 0 4px">${esc(b.title)}</h3>${b.author ? `<div class="amber">${esc(b.author)}</div>` : ""}
      <div class="mut" style="font-size:12px;margin-top:4px">${b.format.toUpperCase()} · ${(b.size / 1048576).toFixed(1)} MB${b.pages ? ` · ${b.pages} ${b.format === "pdf" ? "pages" : "chapters"}` : ""}<br>${esc(b.folder)}</div>
      <div style="margin-top:6px">${st.prog >= .99 ? "Finished" : st.prog > 0 ? Math.round(st.prog * 100) + "% read" : "Not started"}</div></div></div>
    <div class="row" style="margin:10px 0"><button class="pri" data-bk="read">${st.prog > 0 && st.prog < .99 ? "Continue" : "Read"}</button>
      <button data-bk="favt">${st.fav ? "★ Favorite" : "☆ Favorite"}</button><button data-bk="done">${st.prog >= .99 ? "Read again" : "Mark finished"}</button></div>
    <b>Shelves</b><div class="list" style="max-height:200px">${BK.shelves.map((s, i) => `<label class="item"><input type="checkbox" data-bk="shelf" data-i="${i}" ${st.shelves.includes(s) ? "checked" : ""}><span class="grow">${esc(s)}</span></label>`).join("") || '<div class="mut">No shelves yet.</div>'}</div>
    <div class="row"><input type="text" id="newShelf" maxlength="30" placeholder="New shelf (e.g. Magazines)" class="grow"><button data-bk="shelfnew">Add</button></div>
    <div class="row" style="justify-content:flex-end;margin-top:8px"><button data-act="close">Close</button></div>`);
}
/** Put many books on (or take them off) shelves in one go. */
function bulkShelfModal(){
  const picked = BK.list.filter(b => BK.sel.has(bkKey(b)));
  const count = s => picked.filter(b => bkState(b).shelves.includes(s)).length;
  modal(`<h3>Shelves for ${picked.length} ${picked.length === 1 ? "book" : "books"}</h3>
    <div class="mut" style="font-size:12px;margin-bottom:6px">Add puts every selected book on the shelf; Remove takes them off. A book can sit on several shelves.</div>
    <div class="list" style="max-height:300px">${BK.shelves.map((s, i) => { const n = count(s);
      return `<div class="item"><div class="grow"><div class="t">${esc(s)}</div><div class="d">${n === picked.length ? "All selected books are here" : n ? `${n} of ${picked.length} already here` : "None of them yet"}</div></div>
        <button data-bk="bshadd" data-i="${i}" ${n === picked.length ? "disabled" : ""}>Add</button><button data-bk="bshrm" data-i="${i}" ${n ? "" : "disabled"}>Remove</button></div>`; }).join("") || '<div class="mut">No shelves yet. Create one below.</div>'}</div>
    <div class="row"><input type="text" id="bulkShelf" maxlength="30" placeholder="New shelf (e.g. Magazines, Jazz, School)" class="grow"><button data-bk="bshnew">Create and add</button></div>
    <div class="row" style="justify-content:flex-end;margin-top:8px"><button data-act="close">Done</button></div>`);
}
function bulkApply(fn){ BK.list.filter(b => BK.sel.has(bkKey(b))).forEach(b => fn(bkState(b))); bkSave(); }

function foldersModal(){
  modal(`<h3>Book folders</h3><div class="list">${BK.folders.map((f, i) => `<div class="item"><span class="grow">${esc(f)}</span><button class="link warn" data-bk="rmfolder" data-i="${i}">Remove</button></div>`).join("") || '<div class="mut">No folders yet.</div>'}</div>
    ${BK.shelves.length ? `<b>Shelves</b><div class="list">${BK.shelves.map((s, i) => `<div class="item"><span class="grow">${esc(s)}</span><button class="link warn" data-bk="rmshelf" data-i="${i}">Delete shelf</button></div>`).join("")}</div>` : ""}
    <div class="mut" style="font-size:12px">Removing a folder or shelf only changes the Bookshelf; your files are not touched.</div>
    <div class="row" style="justify-content:flex-end;margin-top:8px"><button data-bk="add">+ Add folder</button><button data-bk="rescan">Rescan</button><button data-act="close">Close</button></div>`);
}

document.addEventListener("click", e => {
  const el = e.target.closest("[data-bk]"); if (!el || el.closest("#reader")) return;
  const a = el.dataset.bk, i = +el.dataset.i, k = el.dataset.k;
  switch (a) {
    case "add": modal(""); bookAddFolder(); break;
    case "open": $("#bookFileInput").click(); break;
    case "folders": foldersModal(); break;
    case "reconnect": bookRescan(true); break;
    case "rescan": modal(""); bookRescan(true); break;
    case "rmfolder": bookRemoveFolder(i).then(foldersModal); break;
    case "rmshelf": { const s = BK.shelves[i]; BK.shelves.splice(i, 1); store.set("av.books.shelves", BK.shelves); Object.values(BK.state).forEach(st => st.shelves = st.shelves.filter(x => x !== s)); bkSave(); foldersModal(); render(); break; }
    case "filter": BK.filter = k; render(); break;
    case "gmode": BK.groupMode = k; BK.group = null; render(); break;
    case "group": BK.group = BK.groupNames[i]; render(); break;
    case "ungroup": BK.group = null; render(); break;
    case "details": {
      const b = BK.shown[i]; if (!b) break;
      if (BK.selecting) { const k = bkKey(b); BK.sel.has(k) ? BK.sel.delete(k) : BK.sel.add(k); render(); } else bookModal(b);
      break; }
    case "selmode": BK.selecting = !BK.selecting; BK.sel.clear(); render(); break;
    case "selall": (BK.shown || []).forEach(b => BK.sel.add(bkKey(b))); render(); break;
    case "selnone": BK.sel.clear(); render(); break;
    case "bulkshelf": bulkShelfModal(); break;
    case "bulkfav": { const all = BK.list.filter(b => BK.sel.has(bkKey(b))).every(b => bkState(b).fav); bulkApply(st => st.fav = !all); render(); break; }
    case "bulkdone": bulkApply(st => st.prog = 1); render(); break;
    case "bshadd": { const sh = BK.shelves[i]; bulkApply(st => { if (!st.shelves.includes(sh)) st.shelves.push(sh); }); bulkShelfModal(); render(); break; }
    case "bshrm": { const sh = BK.shelves[i]; bulkApply(st => st.shelves = st.shelves.filter(x => x !== sh)); bulkShelfModal(); render(); break; }
    case "bshnew": { const sh = $("#bulkShelf").value.trim().slice(0, 30); if (!sh) break;
      if (!BK.shelves.includes(sh)) { BK.shelves.push(sh); store.set("av.books.shelves", BK.shelves); }
      bulkApply(st => { if (!st.shelves.includes(sh)) st.shelves.push(sh); }); bulkShelfModal(); render(); break; }
    case "cont": openBook(BK.cont[i]); break;
    case "read": modal(""); openBook(BK.details); break;
    case "favt": { const st = bkState(BK.details); st.fav = !st.fav; bkSave(); bookModal(BK.details); render(); break; }
    case "done": { const st = bkState(BK.details); if (st.prog >= .99) Object.assign(st, { prog: 0, pos: "" }); else st.prog = 1; bkSave(); bookModal(BK.details); render(); break; }
    case "shelf": { const st = bkState(BK.details), s = BK.shelves[i]; st.shelves = el.checked ? [...new Set(st.shelves.concat(s))] : st.shelves.filter(x => x !== s); bkSave(); render(); return; }
    case "shelfnew": { const s = $("#newShelf").value.trim().slice(0, 30); if (!s) break; if (!BK.shelves.includes(s)) { BK.shelves.push(s); store.set("av.books.shelves", BK.shelves); }
      const st = bkState(BK.details); if (!st.shelves.includes(s)) st.shelves.push(s); bkSave(); bookModal(BK.details); render(); break; }
  }
});
document.addEventListener("input", e => { if (e.target.id === "bookQ") { BK.q = e.target.value; refocus("bookQ"); } });

// ---------------- reader (full window, outside #main so re-renders don't touch it) ----------------
const THEMES = { light: ["#FBFAF7", "#1B1B1B", "#8A5A00"], sepia: ["#F4ECD8", "#4B3A2A", "#8A4B12"], dark: ["#111214", "#D9D6CF", "#F5A524"] };
const R = { book: null, kind: "", close: null };
function readerShell(b, controls){
  closeReader(); const st = bkState(b); st.last = Date.now(); bkSave();
  const el = document.createElement("div"); el.id = "reader";
  el.innerHTML = `<div class="rtop"><button class="link" data-r="close">‹ Shelf</button><div class="grow"><div class="t">${esc(b.title)}</div><div class="d" id="rSub"></div></div>${controls.top || ""}<span class="mut" id="rPage"></span></div>
    <div class="rstage" id="rStage"></div><div class="rzone l" data-r="prev"></div><div class="rzone r" data-r="next"></div>
    <div class="rbot">${controls.bottom || ""}<input type="range" id="rSlider" min="0" max="1" value="0" class="grow"></div>`;
  document.body.appendChild(el); R.book = b; R.el = el; return el;
}
function closeReader(){ if (R.close) { try { R.close(); } catch {} } R.close = null; R.el?.remove(); R.el = null; R.book = null; if (S.tab === "books") render(); }
function openBook(b){ if (!b) return; (b.format === "pdf" ? openPdfReader : openEpubReader)(b).catch(err => { closeReader(); modal(`<h3>Can't open this book</h3><div class="mut">${esc(b.title)}: it may be protected (DRM), damaged or too large for the browser.</div><div class="row" style="justify-content:flex-end"><button data-act="close">Close</button></div>`); console.warn(err); }); }

async function openPdfReader(b){
  const el = readerShell(b, { bottom: '<button data-r="zout">−</button><button data-r="zfit">Fit</button><button data-r="zin">+</button><button data-r="spread" id="rSpread">2-page</button>' });
  el.querySelector("#rSub").textContent = "Loading…"; el.classList.add("pdf");
  const pdf = await openPdf(b.file), N = pdf.numPages, st = bkState(b);
  let spreadOn = store.get("av.books.spread", true), zoom = 1, cur = Math.min(N - 1, Math.max(0, parseInt(st.pos) || 0)), busy = 0;
  const stage = el.querySelector("#rStage"), slider = el.querySelector("#rSlider");
  const wide = () => spreadOn && N > 2 && stage.clientWidth > stage.clientHeight * 1.05;
  const spreads = () => { if (!wide()) return [...Array(N).keys()].map(i => [i]); const s = [[0]]; for (let i = 1; i < N; i += 2) s.push(i + 1 < N ? [i, i + 1] : [i]); return s; };
  let S2 = spreads(); const idxOf = p => Math.max(0, S2.findIndex(s => s.includes(p)));
  async function show(){
    const token = ++busy; S2 = spreads(); const si = idxOf(cur), pages = S2[si];
    slider.max = S2.length - 1; slider.value = si; el.querySelector("#rSpread").classList.toggle("on", spreadOn);
    el.querySelector("#rPage").textContent = (pages.length > 1 ? `${pages[0] + 1}–${pages[1] + 1}` : `${pages[0] + 1}`) + ` / ${N}`;
    el.querySelector("#rSub").textContent = zoom > 1 ? `Zoom ${Math.round(zoom * 100)}% · drag to look around` : "← → or click the edges to turn";
    const w = (stage.clientWidth - 24) / pages.length * zoom, h = (stage.clientHeight - 24) * zoom;
    const row = document.createElement("div"); row.className = "rpages"; const cvs = pages.map(() => document.createElement("canvas")); cvs.forEach(c => row.appendChild(c));
    await Promise.all(pages.map((p, k) => renderPdfPage(pdf, p + 1, cvs[k], w, h)));
    if (token !== busy) return; stage.replaceChildren(row); stage.classList.toggle("zoomed", zoom > 1);
    st.pos = String(pages[0]); st.prog = Math.max(st.prog >= .99 ? 1 : 0, (pages[pages.length - 1] + 1) / N); bkSave();
  }
  const go = d => { const si = Math.min(S2.length - 1, Math.max(0, idxOf(cur) + d)); cur = S2[si][0]; show(); };
  R.nav = { prev: () => go(-1), next: () => go(1) };
  el.addEventListener("click", e => { const a = e.target.closest("[data-r]")?.dataset.r; if (!a) return;
    if (a === "close") closeReader(); else if (a === "prev") go(-1); else if (a === "next") go(1);
    else if (a === "zin") { zoom = Math.min(4, zoom * 1.5); show(); } else if (a === "zout") { zoom = Math.max(1, zoom / 1.5); show(); } else if (a === "zfit") { zoom = 1; show(); }
    else if (a === "spread") { spreadOn = !spreadOn; store.set("av.books.spread", spreadOn); show(); } });
  slider.oninput = () => { cur = S2[+slider.value][0]; show(); };
  stage.addEventListener("dblclick", () => { zoom = zoom > 1 ? 1 : 2; show(); });
  const onResize = () => show(); addEventListener("resize", onResize);
  R.close = () => { removeEventListener("resize", onResize); pdf.destroy(); };
  show();
}

async function openEpubReader(b){
  const el = readerShell(b, { top: '<button data-r="toc">Contents</button>', bottom: '<button data-r="fs-">A−</button><button data-r="fs+">A+</button>' + Object.keys(THEMES).map(t => `<button data-r="th" data-k="${t}" id="rth_${t}">${t[0].toUpperCase() + t.slice(1)}</button>`).join("") });
  const zip = await openZip(b.file), info = await epubInfo(zip); if (!info || !info.spine.length) throw new Error("no spine");
  const st = bkState(b), blobs = new Map(), stage = el.querySelector("#rStage"), slider = el.querySelector("#rSlider");
  let ch = Math.min(info.spine.length - 1, Math.max(0, parseInt(st.pos) || 0)), page = 0, pages = 1, startFrac = parseFloat(st.pos.split(":")[1]) || 0, atEnd = false;
  let font = store.get("av.books.font", 110), theme = store.get("av.books.theme", "light");
  // sandbox without allow-scripts: nothing inside the book can run. allow-same-origin only so this page can lay it out.
  const frame = document.createElement("iframe"); frame.setAttribute("sandbox", "allow-same-origin"); frame.className = "rframe";
  frame.srcdoc = '<!doctype html><html><head><meta charset="utf-8"><style id="avcss"></style></head><body></body></html>';
  stage.appendChild(frame); await new Promise(r => frame.onload = r);
  const doc = frame.contentDocument, mime = p => ({ jpg: "image/jpeg", jpeg: "image/jpeg", png: "image/png", gif: "image/gif", svg: "image/svg+xml", webp: "image/webp" })[p.split(".").pop().toLowerCase()] || "";
  async function blobUrl(path){ if (blobs.has(path)) return blobs.get(path); const bytes = await zip.read(path); const u = bytes && mime(path) ? URL.createObjectURL(new Blob([bytes], { type: mime(path) })) : ""; blobs.set(path, u); return u; }
  async function cssText(text, from){ // only images via url(); fonts, @import and remote addresses are dropped
    text = text.replace(/@import[^;]+;/gi, "");
    const urls = [...text.matchAll(/url\(\s*(['"]?)([^'")]+)\1\s*\)/gi)];
    for (const m of urls) { const ref = m[2].trim(); const u = /^(https?:|data:|\/\/)/i.test(ref) ? "" : await blobUrl(normPath(dirOf(from) + safeDecode(ref.split("#")[0]))); text = text.split(m[0]).join(u ? `url("${u}")` : "none"); }
    return text;
  }
  function baseCss(){
    const [bg, fg, link] = THEMES[theme], two = frame.clientWidth > 900, n = two ? 2 : 1, P = two ? 36 : 24;
    return `html{margin:0!important;padding:0!important;height:100vh!important;overflow:hidden!important;background:${bg}!important}
      body{margin:0!important;box-sizing:border-box!important;height:100vh!important;padding:34px ${P}px!important;column-gap:${2 * P}px!important;column-width:calc((100vw - ${n * 2 * P}px) / ${n})!important;column-count:auto!important;column-fill:auto!important;
        background:${bg}!important;color:${fg}!important;font-size:${font}%!important;line-height:1.6!important;font-family:Georgia,"Iowan Old Style","Palatino",serif;overflow-wrap:break-word;-webkit-text-size-adjust:none}
      body *{color:inherit!important;background-color:transparent!important;max-width:100%}a{color:${link}!important;text-decoration:none}
      img,svg,image,video{max-width:100%!important;max-height:calc(100vh - 90px)!important;height:auto!important;object-fit:contain;break-inside:avoid}
      p{orphans:2;widows:2}`;
  }
  const measure = () => { pages = Math.max(1, Math.ceil((doc.documentElement.scrollWidth - 2) / frame.clientWidth)); };
  function goPage(p){ measure(); page = Math.min(pages - 1, Math.max(0, p)); doc.documentElement.scrollLeft = doc.body.scrollLeft = page * frame.clientWidth; status(); }
  function status(){
    el.querySelector("#rSub").textContent = info.toc[info.spine[ch]] || `Chapter ${ch + 1}`;
    el.querySelector("#rPage").textContent = `Ch ${ch + 1}/${info.spine.length} · ${page + 1}/${pages}`;
    slider.max = info.spine.length - 1; slider.value = ch;
    Object.keys(THEMES).forEach(t => el.querySelector("#rth_" + t).classList.toggle("on", t === theme));
    st.pos = `${ch}:${(page / pages).toFixed(4)}`; st.prog = Math.max(st.prog >= .99 ? 1 : 0, (ch + (page + 1) / pages) / info.spine.length); bkSave();
    el.style.setProperty("--rbg", THEMES[theme][0]);
  }
  async function loadChapter(c, opts = {}){
    ch = Math.min(info.spine.length - 1, Math.max(0, c)); const path = info.spine[ch];
    const raw = await zip.text(path) || "";
    const d = parseXml(raw, "application/xhtml+xml") || new DOMParser().parseFromString(raw, "text/html");
    d.querySelectorAll("script,iframe,frame,object,embed,form,input,button,textarea,select,base,meta,audio,video,link:not([rel~=stylesheet])").forEach(n => n.remove());
    for (const n of d.querySelectorAll("*")) for (const at of [...n.attributes]) { const nm = at.name.toLowerCase();
      if (nm.startsWith("on") || nm === "srcset" || ((nm === "href" || nm.endsWith(":href") || nm === "src" || nm === "action" || nm === "formaction") && /^\s*(javascript|vbscript|data:text)/i.test(at.value))) n.removeAttribute(at.name); }
    const styles = [];
    for (const l of d.querySelectorAll("link[rel~=stylesheet]")) { const p = normPath(dirOf(path) + safeDecode((l.getAttribute("href") || "").split("#")[0])); const t = await zip.text(p); if (t) styles.push(await cssText(t, p)); l.remove(); }
    for (const s of d.querySelectorAll("style")) { styles.push(await cssText(s.textContent, path)); s.remove(); }
    for (const img of d.querySelectorAll("img[src]")) { const s = img.getAttribute("src"); img.setAttribute("src", /^https?:|^\/\//i.test(s) ? "" : await blobUrl(normPath(dirOf(path) + safeDecode(s)))); }
    for (const im of byTag(d, "image")) { const at = im.getAttribute("href") != null ? "href" : "xlink:href"; const s = im.getAttribute(at) || im.getAttributeNS("http://www.w3.org/1999/xlink", "href");
      if (s) { const u = /^https?:/i.test(s) ? "" : await blobUrl(normPath(dirOf(path) + safeDecode(s))); im.setAttribute("href", u); im.removeAttributeNS("http://www.w3.org/1999/xlink", "href"); } }
    const body = d.body || d.documentElement;
    doc.head.querySelectorAll("style.book").forEach(s => s.remove());
    styles.forEach(t => { const s = doc.createElement("style"); s.className = "book"; s.textContent = t; doc.head.insertBefore(s, doc.getElementById("avcss")); });
    doc.getElementById("avcss").textContent = baseCss();
    doc.body.replaceChildren(...[...body.childNodes].map(n => doc.importNode(n, true)));
    await Promise.all([...doc.images].map(im => im.complete ? 0 : new Promise(r => { im.onload = im.onerror = r; setTimeout(r, 1500); })));
    await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)));
    measure(); goPage(opts.atEnd ? pages - 1 : Math.floor((opts.frac || 0) * pages));
  }
  const next = () => page < pages - 1 ? goPage(page + 1) : ch < info.spine.length - 1 && loadChapter(ch + 1);
  const prev = () => page > 0 ? goPage(page - 1) : ch > 0 && loadChapter(ch - 1, { atEnd: true });
  const restyle = () => { const f = page / pages; doc.getElementById("avcss").textContent = baseCss(); requestAnimationFrame(() => goPage(Math.floor(f * Math.max(1, (measure(), pages))))); };
  R.nav = { prev, next };
  el.addEventListener("click", e => { const t = e.target.closest("[data-r]"); if (!t) return; const a = t.dataset.r;
    if (a === "close") closeReader(); else if (a === "prev") prev(); else if (a === "next") next();
    else if (a === "fs-" || a === "fs+") { font = Math.min(220, Math.max(70, font + (a === "fs+" ? 10 : -10))); store.set("av.books.font", font); restyle(); }
    else if (a === "th") { theme = t.dataset.k; store.set("av.books.theme", theme); restyle(); }
    else if (a === "toc") modal(`<h3>Contents</h3><div class="list">${info.spine.map((p, i) => `<div class="item ${i === ch ? "on" : ""}" data-r2="ch" data-i="${i}"><span class="t">${esc(info.toc[p] || "Chapter " + (i + 1))}</span></div>`).join("")}</div><div class="row" style="justify-content:flex-end"><button data-act="close">Close</button></div>`); });
  R.toc = i => loadChapter(i);
  slider.oninput = () => loadChapter(+slider.value);
  const onResize = () => restyle(); addEventListener("resize", onResize);
  R.close = () => { removeEventListener("resize", onResize); blobs.forEach(u => u && URL.revokeObjectURL(u)); };
  await loadChapter(ch, { frac: startFrac });
}
document.addEventListener("click", e => { const t = e.target.closest("[data-r2=ch]"); if (t && R.toc) { modal(""); R.toc(+t.dataset.i); } });
document.addEventListener("keydown", e => {
  if (!R.el || $("#modal").innerHTML || /INPUT|TEXTAREA/.test(document.activeElement?.tagName) && document.activeElement.type !== "range") return;
  if (e.key === "Escape") closeReader();
  else if (["ArrowRight", "PageDown", " "].includes(e.key)) { e.preventDefault(); R.nav?.next(); }
  else if (["ArrowLeft", "PageUp"].includes(e.key)) { e.preventDefault(); R.nav?.prev(); }
});
