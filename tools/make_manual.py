#!/usr/bin/env python3
"""Builds the in-app manual: docs/manual/AudioVerse-Manual.md -> app assets (EPUB + manual.json).

Run after editing the manual, and bump its `version:` to the app's versionName.
A unit test (ManualTest) fails the build if the manual's version and the app's differ,
so every release ships a manual that matches it.

    python3 tools/make_manual.py

Needs Pillow for the cover (pip install pillow). Output is deterministic (fixed zip timestamps).
"""
import html, io, json, re, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "docs/manual/AudioVerse-Manual.md"
OUT = ROOT / "audioverse/app/src/main/assets/manual"

def front_matter(text):
    m = re.match(r"---\n(.*?)\n---\n", text, re.S)
    meta = dict(l.split(":", 1) for l in m.group(1).splitlines()) if m else {}
    return {k.strip(): v.strip() for k, v in meta.items()}, text[m.end():] if m else text

def inline(s):
    s = html.escape(s, quote=False)
    s = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)
    s = re.sub(r"`(.+?)`", r"<code>\1</code>", s)
    return s

def body_html(lines):
    out, i = [], 0
    while i < len(lines):
        l = lines[i]
        if not l.strip(): i += 1; continue
        if l.startswith("### "): out.append(f"<h3>{inline(l[4:])}</h3>"); i += 1; continue
        if l.startswith("|"):
            rows = []
            while i < len(lines) and lines[i].startswith("|"):
                cells = [c.strip() for c in lines[i].strip().strip("|").split("|")]
                if not all(re.fullmatch(r"-+", c) for c in cells): rows.append(cells)
                i += 1
            t = "<table><thead><tr>" + "".join(f"<th>{inline(c)}</th>" for c in rows[0]) + "</tr></thead><tbody>"
            t += "".join("<tr>" + "".join(f"<td>{inline(c)}</td>" for c in r) + "</tr>" for r in rows[1:]) + "</tbody></table>"
            out.append(t); continue
        for marker, tag, pat in (("- ", "ul", r"- "), ("1. ", "ol", r"\d+\. ")):
            if re.match(pat, l):
                items = []
                while i < len(lines) and re.match(pat, lines[i]):
                    items.append(f"<li>{inline(re.sub('^' + pat, '', lines[i]))}</li>"); i += 1
                out.append(f"<{tag}>" + "".join(items) + f"</{tag}>"); break
        else:
            para = []
            while i < len(lines) and lines[i].strip() and not re.match(r"(#|\||- |\d+\. )", lines[i]):
                para.append(lines[i]); i += 1
            out.append(f"<p>{inline(' '.join(para))}</p>")
    return "\n".join(out)

def chapters(md):
    chs, cur = [], None
    for l in md.splitlines():
        if l.startswith("# ") or l.startswith("## "):
            cur = {"title": l.lstrip("#").strip(), "lines": []}; chs.append(cur)
        elif cur is not None:
            cur["lines"].append(l)
    return chs

CSS = """body{font-family:serif;line-height:1.5;margin:0 4%}
h1{font-size:1.6em;margin:.6em 0 .4em}h3{font-size:1.1em;margin:1.2em 0 .3em}
table{border-collapse:collapse;width:100%;margin:.8em 0;font-size:.92em}
th,td{border:1px solid #999;padding:.3em .45em;text-align:left;vertical-align:top}th{background:#eee}
li{margin:.2em 0}code{font-family:monospace}.ver{color:#666;font-size:.9em}"""

def page(title, body):
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="en"><head><meta charset="utf-8"/><title>{html.escape(title)}</title><link rel="stylesheet" href="style.css"/></head>
<body>{body}</body></html>"""

def cover_png(version):
    from PIL import Image, ImageDraw, ImageFont
    W, H = 1200, 1800
    img = Image.new("RGB", (W, H), (13, 16, 26))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, W, 520], fill=(240, 166, 42))
    def font(size, bold=True):
        for p in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",):
            try: return ImageFont.truetype(p, size)
            except OSError: pass
        return ImageFont.load_default()
    d.text((90, 150), "AUDIOVERSE", font=font(130), fill=(13, 16, 26))
    d.text((90, 320), "Music · Radio · TV · DJ · Books", font=font(52, False), fill=(13, 16, 26))
    d.text((90, 700), "Manual", font=font(170), fill=(255, 255, 255))
    d.text((90, 930), f"Version {version}", font=font(64, False), fill=(240, 166, 42))
    for k in range(9):  # equaliser bars
        h = [180, 320, 240, 420, 300, 380, 200, 340, 260][k]
        d.rectangle([90 + k * 115, 1650 - h, 90 + k * 115 + 70, 1650], fill=(240, 166, 42) if k % 2 == 0 else (90, 100, 130))
    b = io.BytesIO(); img.save(b, "PNG"); return b.getvalue()

def main():
    meta, md = front_matter(SRC.read_text(encoding="utf-8"))
    version = meta.get("version") or sys.exit("manual has no version")
    chs = chapters(md)
    files, manifest, spine, nav = [], [], [], []
    for n, ch in enumerate(chs, 1):
        name = f"ch{n:02d}.xhtml"
        head = f"<h1>{inline(ch['title'])}</h1>" + (f"<p class='ver'>AudioVerse {html.escape(version)} · {html.escape(meta.get('date', ''))}</p>" if n == 1 else "")
        files.append((f"OEBPS/{name}", page(ch["title"], head + body_html(ch["lines"]))))
        manifest.append(f'<item id="c{n}" href="{name}" media-type="application/xhtml+xml"/>')
        spine.append(f'<itemref idref="c{n}"/>')
        nav.append((name, ch["title"]))
    navx = page("Contents", "<nav epub:type='toc' id='toc'><h1>Contents</h1><ol>" + "".join(f"<li><a href='{h}'>{html.escape(t)}</a></li>" for h, t in nav) + "</ol></nav>")
    ncx = ('<?xml version="1.0" encoding="utf-8"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="com.jaygordonai.audioverse.manual"/></head>'
           '<docTitle><text>AudioVerse Manual</text></docTitle><navMap>' +
           "".join(f'<navPoint id="n{i}" playOrder="{i}"><navLabel><text>{html.escape(t)}</text></navLabel><content src="{h}"/></navPoint>' for i, (h, t) in enumerate(nav, 1)) + "</navMap></ncx>")
    opf = f"""<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="uid">com.jaygordonai.audioverse.manual</dc:identifier><dc:title>AudioVerse Manual</dc:title><dc:creator>JayGordonAI</dc:creator>
<dc:language>en</dc:language><meta property="dcterms:modified">{meta.get('date', '2026-01-01')}T00:00:00Z</meta><meta name="cover" content="cover"/></metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
<item id="css" href="style.css" media-type="text/css"/><item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>
{''.join(manifest)}</manifest>
<spine toc="ncx">{''.join(spine)}</spine></package>"""
    OUT.mkdir(parents=True, exist_ok=True)
    epub = OUT / "AudioVerse-Manual.epub"
    def add(z, name, data, store=False):
        info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED if store else zipfile.ZIP_DEFLATED
        z.writestr(info, data)
    with zipfile.ZipFile(epub, "w") as z:
        add(z, "mimetype", "application/epub+zip", store=True)
        add(z, "META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        add(z, "OEBPS/content.opf", opf); add(z, "OEBPS/nav.xhtml", navx); add(z, "OEBPS/toc.ncx", ncx)
        add(z, "OEBPS/style.css", CSS); add(z, "OEBPS/cover.png", cover_png(version))
        for name, data in files: add(z, name, data)
    (OUT / "manual.json").write_text(json.dumps({"version": version, "date": meta.get("date", ""), "chapters": len(chs)}) + "\n")
    print(f"Manual {version}: {len(chs)} chapters, {epub.stat().st_size // 1024} KB")

if __name__ == "__main__":
    main()
