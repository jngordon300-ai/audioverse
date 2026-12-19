package com.jaygordonai.audioverse.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.books.Book
import com.jaygordonai.audioverse.app.theme.AV
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Magazine-style PDF reader: swipe to turn, two-page spreads in landscape (cover alone), pinch or
 * double-tap to zoom, tap for controls. Pages are drawn on the phone with Android's PdfRenderer;
 * nothing is uploaded.
 */
@Composable
fun PdfReader(book: Book, onClose: () -> Unit, onProgress: (page: Int, pages: Int) -> Unit) {
    val ctx = LocalContext.current
    val renderer = remember(book.uri) {
        try { ctx.contentResolver.openFileDescriptor(Uri.parse(book.uri), "r")?.let { pfd -> PdfHolder(pfd, PdfRenderer(pfd)) } } catch (_: Exception) { null }
    }
    val dispatcher = remember { Executors.newSingleThreadExecutor().asCoroutineDispatcher() } // PdfRenderer is single-threaded
    DisposableEffect(renderer) { onDispose { renderer?.close(); dispatcher.close() } }
    BackHandler(onBack = onClose)

    if (renderer == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Can't open this PDF. It may be protected or moved.", color = AV.Text)
                TextButton(onClick = onClose) { Text("Back", color = AV.Amber) }
            }
        }
        return
    }
    val pages = renderer.r.pageCount
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE && pages > 2
    // spreads: [0], [1,2], [3,4]… in landscape (magazine layout: cover on its own)
    val spreads: List<List<Int>> = remember(landscape, pages) {
        if (!landscape) (0 until pages).map { listOf(it) }
        else listOf(listOf(0)) + (1 until pages step 2).map { if (it + 1 < pages) listOf(it, it + 1) else listOf(it) }
    }
    fun spreadOf(page: Int) = spreads.indexOfFirst { page in it }.coerceAtLeast(0)
    val startPage = book.position.toIntOrNull()?.coerceIn(0, pages - 1) ?: 0
    val pager = rememberPagerState(initialPage = spreadOf(startPage)) { spreads.size }
    var controls by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(pager.currentPage) {
        zoom = 1f; pan = Offset.Zero
        val first = spreads[pager.currentPage].first()
        onProgress(first, pages)
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0D))) {
        HorizontalPager(
            state = pager, userScrollEnabled = zoom <= 1.01f, beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    // two fingers: zoom; zoomed in: pan. Consumed before the pager sees it.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val fingers = ev.changes.count { it.pressed }
                            if (fingers >= 2 || zoom > 1.01f) {
                                zoom = (zoom * ev.calculateZoom()).coerceIn(1f, 5f)
                                pan = if (zoom <= 1.01f) Offset.Zero else {
                                    val p = pan + ev.calculatePan()
                                    val mx = size.width * (zoom - 1) / 2; val my = size.height * (zoom - 1) / 2
                                    Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
                                }
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { zoom = if (zoom > 1.01f) 1f else 2.5f; pan = Offset.Zero },
                        onTap = { o ->
                            val w = size.width
                            when {
                                zoom > 1.01f -> controls = !controls
                                o.x < w * 0.22f -> scope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) }
                                o.x > w * 0.78f -> scope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(spreads.size - 1)) }
                                else -> controls = !controls
                            }
                        }
                    )
                }
        ) { idx ->
            val zoomed = idx == pager.currentPage
            Row(
                Modifier.fillMaxSize().graphicsLayer {
                    if (zoomed) { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }
                },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
            ) {
                for (p in spreads[idx]) PdfPage(renderer, p, dispatcher, Modifier.weight(1f, fill = spreads[idx].size > 1).fillMaxHeight())
            }
        }

        if (controls) {
            Row(Modifier.fillMaxWidth().background(Color(0xCC000000)).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("‹ Shelf", color = AV.Amber) }
                Text(book.title, color = AV.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val sp = spreads[pager.currentPage]
                Text(if (sp.size == 2) "${sp[0] + 1}–${sp[1] + 1} / $pages" else "${sp[0] + 1} / $pages", color = AV.TextMuted, fontSize = 12.sp)
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xCC000000)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Slider(
                    value = pager.currentPage.toFloat(), valueRange = 0f..(spreads.size - 1).coerceAtLeast(1).toFloat(),
                    onValueChange = { v -> scope.launch { pager.scrollToPage(v.toInt().coerceIn(0, spreads.size - 1)) } }
                )
                Text("Swipe or tap the edges to turn · pinch or double-tap to zoom" + if (!landscape && pages > 2) " · turn the phone for two-page spreads" else "", color = AV.TextMuted, fontSize = 11.sp)
            }
        }
    }
}

internal class PdfHolder(private val pfd: ParcelFileDescriptor, val r: PdfRenderer) {
    fun close() { try { r.close() } catch (_: Exception) { }; try { pfd.close() } catch (_: Exception) { } }
}

@Composable
private fun PdfPage(h: PdfHolder, page: Int, dispatcher: kotlinx.coroutines.CoroutineDispatcher, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val targetW = with(density) { maxWidth.toPx() }.toInt().coerceIn(300, 1400) * 2 // 2× for sharp zoom
        val bmp by produceState<Bitmap?>(null, page, targetW) {
            value = withContext(dispatcher) {
                try {
                    h.r.openPage(page).use { p ->
                        val w = targetW.coerceAtMost(2400)
                        val ht = (w.toLong() * p.height / p.width.coerceAtLeast(1)).toInt().coerceIn(1, 3600)
                        Bitmap.createBitmap(w, ht, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(AColor.WHITE)
                            p.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                } catch (_: Exception) { null }
            }
        }
        val b = bmp
        if (b == null) CircularProgressIndicator(color = AV.Amber)
        else Image(b.asImageBitmap(), contentDescription = "Page ${page + 1}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}
