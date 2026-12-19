package com.jaygordonai.audioverse.app.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jaygordonai.audioverse.app.books.Book
import com.jaygordonai.audioverse.app.books.Bookshelf
import com.jaygordonai.audioverse.app.books.Epub
import com.jaygordonai.audioverse.app.books.EpubInfo
import com.jaygordonai.audioverse.app.theme.AV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile

private data class ReaderTheme(val name: String, val bg: String, val fg: String, val link: String, val ui: Color)
private val THEMES = listOf(
    ReaderTheme("Light", "#FBFAF7", "#1B1B1B", "#8A5A00", Color(0xFFFBFAF7)),
    ReaderTheme("Sepia", "#F4ECD8", "#4B3A2A", "#8A4B12", Color(0xFFF4ECD8)),
    ReaderTheme("Dark", "#111214", "#D9D6CF", "#F5A524", Color(0xFF111214))
)

/**
 * Book-style EPUB reader. Chapters are served to a WebView from the book file itself
 * (https://book.local/…), with the book's own scripts removed and every other address refused:
 * the reader never goes online. Pages turn sideways (CSS columns); progress is saved per chapter.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EpubReader(book: Book, onClose: () -> Unit, onProgress: (position: String, progress: Float, chapters: Int) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("audioverse_reader", android.content.Context.MODE_PRIVATE) }
    var zip by remember { mutableStateOf<ZipFile?>(null) }
    var info by remember { mutableStateOf<EpubInfo?>(null) }
    var failed by remember { mutableStateOf(false) }
    var chapter by remember { mutableIntStateOf(book.position.substringBefore(':').toIntOrNull() ?: 0) }
    var startFraction by remember { mutableStateOf(book.position.substringAfter(':', "").toFloatOrNull() ?: 0f) }
    var startAtEnd by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var pages by remember { mutableIntStateOf(1) }
    var font by remember { mutableIntStateOf(prefs.getInt("font", 110)) }
    var theme by remember { mutableIntStateOf(prefs.getInt("theme", 0).coerceIn(0, 2)) }
    var controls by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    BackHandler { if (showToc) showToc = false else onClose() }

    LaunchedEffect(book.id) {
        withContext(Dispatchers.IO) {
            try {
                val f = Bookshelf.readerCopy(ctx, book) ?: error("copy")
                val z = ZipFile(f)
                val i = Epub.parse { p -> z.getEntry(p)?.let { e -> z.getInputStream(e).use { it.readBytes() } } } ?: error("parse")
                zip = z; info = i
                if (chapter !in i.spine.indices) chapter = 0
            } catch (_: Exception) { failed = true }
        }
    }
    DisposableEffect(Unit) { onDispose { try { zip?.close() } catch (_: Exception) { } } }

    val t = THEMES[theme]
    val css = """
        html{margin:0!important;padding:0!important;height:100vh!important;overflow:hidden!important;background:${t.bg}!important}
        body{margin:28px 22px!important;padding:0!important;height:calc(100vh - 56px)!important;column-width:calc(100vw - 44px)!important;column-gap:44px!important;column-fill:auto!important;
             background:${t.bg}!important;color:${t.fg}!important;font-size:$font%!important;line-height:1.6!important;font-family:Georgia,'Noto Serif',serif;-webkit-text-size-adjust:none;overflow-wrap:break-word}
        p,li,span,div,h1,h2,h3,h4,h5,h6,blockquote,td,th,section,article{color:inherit!important;background-color:transparent!important}
        a{color:${t.link}!important}
        img,svg,video,image{max-width:100%!important;max-height:calc(100vh - 80px)!important;height:auto!important;object-fit:contain;break-inside:avoid}
    """.trimIndent().replace("\n", " ")
    val js = "<script>window.avPages=function(){return Math.max(1,Math.ceil((document.body.scrollWidth+44)/window.innerWidth));};" +
        "window.avGo=function(p){var n=avPages();p=Math.max(0,Math.min(n-1,p));document.scrollingElement.scrollLeft=p*window.innerWidth;return n;};</script>"
    val cssNow by rememberUpdatedState(css)

    val i = info
    fun report() { val n = i?.spine?.size ?: 1; onProgress("$chapter:${page.toFloat() / pages}", ((chapter + (page + 1f) / pages) / n).coerceIn(0f, 1f), n) }
    fun go(p: Int) { web?.evaluateJavascript("avGo($p)") { r -> pages = r?.trim('"')?.toIntOrNull() ?: pages; page = p.coerceIn(0, pages - 1); report() } }
    fun loadChapter(c: Int, atEnd: Boolean = false, fraction: Float = 0f) {
        val sp = i?.spine ?: return
        chapter = c.coerceIn(0, sp.size - 1); startAtEnd = atEnd; startFraction = fraction; page = 0
        web?.loadUrl("https://book.local/" + sp[chapter].split('/').joinToString("/") { android.net.Uri.encode(it) })
    }
    fun next() { if (page < pages - 1) go(page + 1) else if (i != null && chapter < i.spine.size - 1) loadChapter(chapter + 1) }
    fun prev() { if (page > 0) go(page - 1) else if (chapter > 0) loadChapter(chapter - 1, atEnd = true) }

    Box(Modifier.fillMaxSize().background(t.ui)) {
        when {
            failed -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Can't open this EPUB. It may be protected (DRM) or damaged.", color = if (theme == 2) AV.Text else Color.Black)
                TextButton(onClick = onClose) { Text("Back to the shelf", color = AV.Amber) }
            }
            i == null || zip == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = AV.Amber)
            else -> {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        WebView(c).apply {
                            settings.javaScriptEnabled = true // only for paging; book scripts are stripped
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.domStorageEnabled = false
                            settings.setSupportZoom(false)
                            isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse {
                                    val url = req.url
                                    if (url.host != "book.local") return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                                    val path = Epub.normalize(url.path?.trimStart('/') ?: "")
                                    val z = zip ?: return notFound()
                                    val entry = z.getEntry(path) ?: return notFound()
                                    val ext = path.substringAfterLast('.').lowercase()
                                    val mime = when (ext) {
                                        "xhtml", "html", "htm", "xml" -> "text/html"; "css" -> "text/css"; "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"
                                        "gif" -> "image/gif"; "svg" -> "image/svg+xml"; "webp" -> "image/webp"; "ttf" -> "font/ttf"; "otf" -> "font/otf"; "woff" -> "font/woff"; "woff2" -> "font/woff2"
                                        else -> "application/octet-stream"
                                    }
                                    val bytes = z.getInputStream(entry).use { it.readBytes() }
                                    if (mime == "text/html") {
                                        var html = Epub.stripScripts(String(bytes, Charsets.UTF_8))
                                        val inject = "<style>${cssNow}</style>$js"
                                        html = if (Regex("(?i)</head>").containsMatchIn(html)) html.replaceFirst(Regex("(?i)</head>"), "$inject</head>") else "$inject$html"
                                        return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(html.toByteArray()))
                                    }
                                    return WebResourceResponse(mime, null, ByteArrayInputStream(bytes))
                                }
                                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest) = true // links inside the book don't navigate away
                                override fun onPageFinished(view: WebView, url: String) {
                                    Handler(Looper.getMainLooper()).postDelayed({
                                        view.evaluateJavascript("avPages()") { r ->
                                            pages = r?.trim('"')?.toIntOrNull() ?: 1
                                            val target = if (startAtEnd) pages - 1 else (startFraction * pages).toInt()
                                            startAtEnd = false; startFraction = 0f
                                            go(target)
                                        }
                                    }, 250)
                                }
                            }
                            web = this
                            loadChapter(chapter, fraction = startFraction)
                        }
                    }
                )
                // touch layer: tap edges or swipe to turn, tap the middle for controls
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(i) {
                            var dx = 0f
                            detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (dx < -60) next() else if (dx > 60) prev() }) { _, d -> dx += d }
                        }
                        .pointerInput(i) {
                            detectTapGestures { o -> when { o.x < size.width * 0.28f -> prev(); o.x > size.width * 0.72f -> next(); else -> controls = !controls } }
                        }
                )
            }
        }

        if (controls && i != null) {
            val dark = theme == 2
            val bar = if (dark) Color(0xEE1B1C1F) else Color(0xEEFFFFFF)
            val fg = if (dark) AV.Text else Color(0xFF1B1B1B)
            Row(Modifier.fillMaxWidth().background(bar).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("‹ Shelf", color = AV.Amber) }
                Column(Modifier.weight(1f)) {
                    Text(book.title, color = fg, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(i.toc[i.spine[chapter]] ?: "Chapter ${chapter + 1}", color = fg.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { showToc = true }) { Text("Contents", color = AV.Amber) }
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(bar).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { font = (font - 10).coerceAtLeast(70); prefs.edit().putInt("font", font).apply(); loadChapter(chapter, fraction = page.toFloat() / pages) }) { Text("A−", color = fg) }
                TextButton(onClick = { font = (font + 10).coerceAtMost(220); prefs.edit().putInt("font", font).apply(); loadChapter(chapter, fraction = page.toFloat() / pages) }) { Text("A+", color = fg, fontSize = 18.sp) }
                THEMES.forEachIndexed { k, th ->
                    Text(th.name, color = if (k == theme) AV.Amber else fg, fontWeight = if (k == theme) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.clickable { theme = k; prefs.edit().putInt("theme", k).apply(); loadChapter(chapter, fraction = page.toFloat() / pages) }.padding(8.dp))
                }
                Box(Modifier.weight(1f))
                Text("Ch ${chapter + 1}/${i.spine.size} · ${page + 1}/$pages", color = fg.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        }
    }

    if (showToc && i != null) {
        AlertDialog(
            onDismissRequest = { showToc = false },
            title = { Text("Contents") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(i.spine) { k, path ->
                        Text(i.toc[path] ?: "Chapter ${k + 1}", color = if (k == chapter) AV.Amber else AV.Text,
                            modifier = Modifier.fillMaxWidth().clickable { showToc = false; controls = false; loadChapter(k) }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { showToc = false }) { Text("Close") } }
        )
    }
}

private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
