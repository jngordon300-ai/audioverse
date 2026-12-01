package com.jaygordonai.audioverse.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.guide.GuideChapter
import com.jaygordonai.audioverse.app.guide.Markdown
import com.jaygordonai.audioverse.app.guide.MdBlock
import com.jaygordonai.audioverse.app.guide.UserGuide
import com.jaygordonai.audioverse.app.theme.AV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads one chapter of the built-in user guide. Native Compose text only: no WebView,
 * nothing loaded from the network, links shown as plain text.
 */
@Composable
fun GuideReader(chapters: List<GuideChapter>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("audioverse_reader", android.content.Context.MODE_PRIVATE) }
    var index by remember { mutableIntStateOf(start.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))) }
    var font by remember { mutableIntStateOf(prefs.getInt("guideFont", 100).coerceIn(80, 160)) }
    BackHandler(onBack = onClose)

    val chapter = chapters.getOrNull(index)
    val blocks by produceState<List<MdBlock>?>(null, chapter?.file) {
        value = chapter?.let { c -> withContext(Dispatchers.Default) { Markdown.parse(UserGuide.read(ctx, c.file)) } } ?: emptyList()
    }
    val list = rememberLazyListState()
    LaunchedEffect(index) { list.scrollToItem(0) }
    val scale = font / 100f

    Column(Modifier.fillMaxSize().background(AV.Ground).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("‹ Shelf", color = AV.Amber) }
            Text(
                chapter?.let { "Guide · ${it.number} of ${chapters.size}" } ?: "Guide",
                color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center
            )
            TextButton(onClick = { font = (font - 10).coerceAtLeast(80); prefs.edit().putInt("guideFont", font).apply() }) { Text("A−", color = AV.Text) }
            TextButton(onClick = { font = (font + 10).coerceAtMost(160); prefs.edit().putInt("guideFont", font).apply() }) { Text("A+", color = AV.Text) }
        }
        HorizontalDivider(color = AV.Line)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val b = blocks
            if (b == null) return@Box
            if (b.isEmpty()) {
                Text("This chapter couldn't be opened.", color = AV.TextMuted, modifier = Modifier.align(Alignment.Center))
                return@Box
            }
            LazyColumn(
                state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item { Spacer(Modifier.height(8.dp)) }
                items(b) { block -> MdBlockView(block, scale) }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
        HorizontalDivider(color = AV.Line)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = index > 0, onClick = { index-- }) { Text("‹ Prev", color = if (index > 0) AV.Amber else AV.Line) }
            Text(
                chapters.getOrNull(index + 1)?.let { "Next: ${it.title}" } ?: "End of the guide",
                color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f), textAlign = TextAlign.Center
            )
            val more = index < chapters.size - 1
            TextButton(enabled = more, onClick = { index++ }) { Text("Next ›", color = if (more) AV.Amber else AV.Line) }
        }
    }
}

@Composable
private fun MdBlockView(block: MdBlock, scale: Float) {
    fun sz(base: Float): TextUnit = (base * scale).sp
    when (block) {
        is MdBlock.Heading -> Text(
            styled(block.text), color = if (block.level == 1) AV.Text else AV.Amber,
            fontSize = sz(when (block.level) { 1 -> 26f; 2 -> 19f; else -> 16f }), fontWeight = FontWeight.Bold,
            lineHeight = sz(when (block.level) { 1 -> 32f; 2 -> 25f; else -> 22f }),
            modifier = Modifier.padding(top = if (block.level == 1) 0.dp else 8.dp)
        )
        is MdBlock.Paragraph -> Text(styled(block.text), color = AV.Text, fontSize = sz(15f), lineHeight = sz(22f))
        is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEach { item -> ListRow("•", item, scale) }
        }
        is MdBlock.Numbered -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { i, item -> ListRow("${i + 1}.", item, scale) }
        }
        is MdBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(AV.Amber))
            Text(styled(block.text), color = AV.TextMuted, fontSize = sz(14f), lineHeight = sz(21f), modifier = Modifier.padding(start = 10.dp))
        }
        is MdBlock.Code -> Text(
            block.text, color = AV.Text, fontFamily = FontFamily.Monospace, fontSize = sz(13f),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(AV.Surface).padding(10.dp)
        )
        is MdBlock.Table -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, AV.Line, RoundedCornerShape(10.dp))
        ) {
            TableRow(block.header, header = true, scale = scale)
            block.rows.forEach { r ->
                HorizontalDivider(color = AV.Line)
                TableRow(r, header = false, scale = scale)
            }
        }
        MdBlock.Rule -> HorizontalDivider(color = AV.Line, modifier = Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun ListRow(marker: String, text: String, scale: Float) {
    Row {
        Text(marker, color = AV.Amber, fontSize = (15f * scale).sp, modifier = Modifier.width((22f * scale).dp))
        Text(styled(text), color = AV.Text, fontSize = (15f * scale).sp, lineHeight = (22f * scale).sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TableRow(cells: List<String>, header: Boolean, scale: Float) {
    Row(Modifier.fillMaxWidth().background(if (header) AV.Surface else Color.Transparent).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        cells.forEach { c ->
            Text(
                styled(c), color = if (header) AV.Amber else AV.Text, fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = (13f * scale).sp, lineHeight = (19f * scale).sp, modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun styled(text: String): AnnotatedString = buildAnnotatedString {
    Markdown.inline(text).forEach { s ->
        withStyle(
            SpanStyle(
                fontWeight = if (s.bold) FontWeight.SemiBold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                fontFamily = if (s.code) FontFamily.Monospace else null,
                background = if (s.code) AV.Surface else Color.Unspecified,
                color = if (s.bold) AV.Text else Color.Unspecified
            )
        ) { append(s.text) }
    }
}

/** A chapter's cover on the guide shelf: amber gradient, chapter number and title. */
@Composable
internal fun GuideCover(chapter: GuideChapter, modifier: Modifier, compact: Boolean = false, onOpen: () -> Unit) {
    val cover = Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(if (compact) 4.dp else 8.dp))
        .background(Brush.verticalGradient(listOf(Color(0xFF3A2A0E), AV.Surface)))
        .border(1.dp, AV.Amber.copy(alpha = 0.5f), RoundedCornerShape(if (compact) 4.dp else 8.dp))
    if (compact) {
        Box(modifier.then(cover).clickable(onClick = onOpen), contentAlignment = Alignment.Center) {
            Text("%02d".format(chapter.number), color = AV.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        return
    }
    Column(modifier.clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(cover.padding(10.dp)) {
            Text("GUIDE", color = AV.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart))
            Text("%02d".format(chapter.number), color = AV.Amber, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
            Text(chapter.title, color = AV.Text, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp, modifier = Modifier.align(Alignment.BottomStart))
        }
        Text(chapter.title, color = AV.Text, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
    }
}
