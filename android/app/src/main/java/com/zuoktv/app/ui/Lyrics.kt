package com.zuoktv.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zuoktv.app.core.LUnit
import com.zuoktv.app.core.Line
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

val Lime = Color(0xFFD7FC70)
val Ink = Color(0xFFF2F3E8)
val Muted = Color(0xFF9AABA0)
val Dim = Color(0xFF829080)

/** The song's lyrics prepared for the screen: empty "♪" break lines dropped (the screen clearing shows a break). */
class Sheet(source: List<Line>) {
    val lines: List<Line>
    val slots: IntArray
    val firstLine: Int

    init {
        val keep = source.indices.filter { source[it].text.isNotBlank() }
        val remap = keep.withIndex().associate { (n, i) -> i to n }
        lines = keep.map { i -> source[i].copy().also { l -> l.over = l.over?.let { remap[it] } } }
        firstLine = if (lines.isEmpty()) -1 else 0
        slots = IntArray(lines.size)
        var slot = 0
        for (i in lines.indices) { if (breakAfter(i - 1)) slot = 0; slots[i] = slot; slot = slot xor 1 }
    }

    fun startOf(i: Int): Double = lines.getOrNull(i)?.let { it.start ?: it.t } ?: Double.POSITIVE_INFINITY
    fun endOf(i: Int): Double = lines.getOrNull(i)?.units?.lastOrNull()?.to ?: startOf(i + 1)
    fun breakAfter(i: Int) = i >= 0 && startOf(i + 1) - endOf(i) > GAP

    /** The line being sung at [time]: the last whose sung words have started. */
    fun index(time: Double): Int {
        var index = -1
        for (i in lines.indices) { if (startOf(i) <= time) index = i else break }
        return index
    }

    /** Two-line KTV, like static/tv.js twoLines(): which lines are up at [time]. */
    fun twoLines(index: Int, time: Double): List<Int> {
        if (firstLine < 0) return emptyList()
        var shown = when {
            index < 0 -> listOf(firstLine, firstLine + 1)
            lines[index].over != null -> listOf(index - 1, index)
            index > 0 && time < endOf(index - 1) && !breakAfter(index - 1) -> listOf(index - 1, index)
            breakAfter(index) && time > endOf(index) + HOLD -> if (time < startOf(index + 1) - COUNT_IN) emptyList() else listOf(index + 1, index + 2)
            breakAfter(index) -> if (index > 0 && !breakAfter(index - 1)) listOf(index - 1, index) else listOf(index)
            else -> listOf(index, index + 1)
        }
        shown = shown.filter { it >= 0 && it < lines.size && (it == shown.last() || !breakAfter(it)) }
        return shown
    }

    companion object {
        const val GAP = 4.0
        const val HOLD = 1.0
        const val COUNT_IN = 4.0
    }
}

enum class Wipe { FUTURE, ACTIVE, PAST }

private fun fill(time: Double, from: Double, to: Double) = ((time - from) / max(0.05, to - from)).coerceIn(0.0, 1.0).toFloat()

/** Text that fills left to right in lime as it is sung; [time] is read only while drawing, so frames don't recompose. */
@Composable
fun WipeText(text: String, style: TextStyle, base: Color, wipe: Wipe, from: Double, to: Double, time: State<Double>) {
    Box {
        Text(text, style = style.copy(color = if (wipe == Wipe.PAST) Lime else base), softWrap = false, maxLines = 1)
        if (wipe == Wipe.ACTIVE) {
            Text(text, style = style.copy(color = Lime), softWrap = false, maxLines = 1, modifier = Modifier.drawWithContent {
                val p = fill(time.value, from, to)
                if (p > 0f) clipRect(right = size.width * p) { this@drawWithContent.drawContent() }
            })
        }
    }
}

private val shadow = Shadow(Color.Black, Offset(0f, 3f), 10f)

/** One lyric line: each character or word with its pronunciation guide above it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LyricLine(line: Line, guide: String, size: TextUnit, wipe: Wipe, base: Color, time: State<Double>, dots: String = "",
              align: Alignment.Horizontal = Alignment.CenterHorizontally) {
    val style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold, shadow = shadow)
    val guideStyle = TextStyle(fontSize = size * 0.32f, fontWeight = FontWeight.Medium, shadow = shadow)
    val units = line.units ?: listOf(LUnit(line.text, line.t, line.t))
    val showGuide = guide != "off"
    Column(horizontalAlignment = align) {
        Text(dots, style = TextStyle(fontSize = size * 0.42f, color = Lime, letterSpacing = size * 0.2f, shadow = shadow))
        FlowRow(horizontalArrangement = when (align) { Alignment.Start -> Arrangement.Start; Alignment.End -> Arrangement.End; else -> Arrangement.Center },
            verticalArrangement = Arrangement.Bottom) {
            var n = 0
            while (n < units.size) {
                val unit = units[n]
                // A kanji word's kana reading spans its whole group and fills across it.
                var end = n
                if (guide == "kana" && unit.group != null) while (end + 1 < units.size && units[end + 1].group == unit.group) end++
                val group = units.subList(n, end + 1)
                val reading = group.first().guide(guide)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (showGuide) WipeText(reading.ifEmpty { " " }, guideStyle, Ink, wipe, group.first().from, group.last().to, time)
                    Row { group.forEach { u -> WipeText(u.text, style, if (wipe == Wipe.FUTURE) base else Ink, wipe, u.from, u.to, time) } }
                }
                n = end + 1
            }
        }
    }
}

/** The lyrics panel for the song on stage, in the room's layout: two lines (KTV), a scrolling list, or off. */
@Composable
fun LyricsView(sheet: Sheet, mode: String, guide: String, scale: Double, hasVideo: Boolean, classic: Boolean, time: State<Double>, width: Dp) {
    if (mode == "off" || sheet.lines.isEmpty()) return
    val index by remember(sheet) { derivedStateOf { sheet.index(time.value) } }
    val lead = sheet.lines.getOrNull(index)?.over ?: index
    val base = if (hasVideo) Color(0x99FFFFFF) else Dim
    // Count-in: dots count down to the first line, and in two-line mode to the line after a break.
    val dotsFor by remember(sheet, mode) {
        derivedStateOf {
            val resume = if (mode == "two" && sheet.breakAfter(index)) index + 1 else sheet.firstLine
            val left = sheet.startOf(resume) - time.value
            resume to if (left > 0 && left <= Sheet.COUNT_IN) "●".repeat(min(3, ceil(left).toInt())) else ""
        }
    }
    val waitingIntro by remember(sheet) { derivedStateOf { sheet.startOf(sheet.firstLine) - time.value > Sheet.COUNT_IN } }

    if (mode == "two") {
        val shown by remember(sheet) { derivedStateOf { sheet.twoLines(sheet.index(time.value), time.value) } }
        // One size for the whole song: every line on one line, down to 70% of the chosen size.
        val measurer = rememberTextMeasurer()
        val room = width.value
        val roomPx = with(androidx.compose.ui.platform.LocalDensity.current) { width.toPx() }
        val baseSize = room * 0.07f * scale.toFloat()
        val fit = remember(sheet, scale, width) {
            val widest = sheet.lines.maxOfOrNull { l ->
                measurer.measure(l.text, TextStyle(fontSize = baseSize.sp, fontWeight = FontWeight.Bold), softWrap = false).size.width.toFloat()
            } ?: 1f
            (min(1f, roomPx / max(1f, widest) * 0.98f)).coerceAtLeast(0.7f)
        }
        val size = (baseSize * fit).sp
        Column(Modifier.fillMaxWidth().alpha(if (waitingIntro && dotsFor.second.isEmpty()) 0f else 1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (slot in 0..1) {
                val i = shown.firstOrNull { sheet.slots[it] == slot }
                Box(Modifier.fillMaxWidth().heightIn(min = (size.value * if (guide != "off") 2.0f else 1.6f).dp),
                    contentAlignment = if (slot == 0) Alignment.CenterStart else Alignment.CenterEnd) {
                    AnimatedContent(targetState = i, transitionSpec = {
                        (fadeIn(tween(480, 110)) + slideInVertically(tween(480, 110)) { it / 4 }) togetherWith
                            (fadeOut(tween(240)) + slideOutVertically(tween(240)) { -it / 5 })
                    }, label = "slot$slot") { line ->
                        if (line != null) {
                            val wipe = when { line == index || line == lead -> Wipe.ACTIVE; line < lead -> Wipe.PAST; else -> Wipe.FUTURE }
                            LyricLine(sheet.lines[line], guide, size, wipe, base, time, if (dotsFor.first == line) dotsFor.second else "",
                                if (slot == 0) Alignment.Start else Alignment.End)
                        }
                    }
                }
            }
        }
    } else {
        val list = rememberLazyListState()
        val size = (width.value * 0.028f * scale.toFloat()).sp
        LaunchedEffect(lead) { list.animateScrollToItem(max(0, lead - 1).coerceAtMost(max(0, sheet.lines.size - 1))) }
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp).alpha(if (waitingIntro && dotsFor.second.isEmpty()) 0f else 1f),
            horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(vertical = 40.dp)) {
            itemsIndexed(sheet.lines) { i, line ->
                val wipe = when { i == index || i == lead -> Wipe.ACTIVE; i < lead -> Wipe.FUTURE; else -> Wipe.FUTURE }
                Box(Modifier.padding(vertical = 10.dp).alpha(if (i < lead) 0.4f else 1f)) {
                    LyricLine(line, guide, size, wipe, if (wipe == Wipe.ACTIVE) Ink else base, time, if (dotsFor.first == i) dotsFor.second else "")
                }
            }
        }
    }
}
