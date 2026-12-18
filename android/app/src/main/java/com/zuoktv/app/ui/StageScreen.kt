package com.zuoktv.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zuoktv.app.core.Item
import com.zuoktv.app.core.RoomState
import com.zuoktv.app.net.KtvClient
import com.zuoktv.app.net.Link
import com.zuoktv.app.player.Stage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.random.Random

private val STEPS = mapOf("queued" to "Waiting", "downloading" to "Downloading", "separating" to "Separating vocals", "syncing" to "Finding lyrics",
    "ready" to "Ready", "error" to "Error preparing")
private val SUBSTEPS = mapOf("video" to "Downloading video", "timing" to "Timing lyrics")
fun prepStatus(i: Item): String {
    val text = SUBSTEPS[i.step] ?: STEPS[i.status] ?: "Preparing"
    val pct = i.progress?.let { (it * 100).roundToInt() }
    return if (pct == null || i.status == "error") text else "$text $pct%"
}
fun clock(seconds: Double): String { val s = seconds.coerceAtLeast(0.0).toInt(); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
val GUIDE_BADGES = mapOf("off" to ("–" to "Guide off"), "latin" to ("Aa" to "Romanization"), "jyutping" to ("粵" to "Jyutping"), "taigi" to ("台" to "台語"),
    "hangul" to ("가" to "한글"), "kana" to ("あ" to "Japanese kana"))

data class Badge(val id: Long, val icon: String, val name: String, val value: String)
data class Cheer(val id: Long, val emoji: String, val x: Float)

@Composable
fun StageScreen(client: KtvClient, stage: Stage, settingsOpen: Boolean = false) {
    val state by client.state.collectAsState()
    val link by client.link.collectAsState()
    val lyricsPair by client.lyrics.collectAsState()
    val remoteUrl by client.remoteUrl.collectAsState()
    val status by stage.status.collectAsState()
    val videoShown by stage.videoShown.collectAsState()
    val ambientShown by stage.ambientShown.collectAsState()
    val serverError by client.error.collectAsState()
    val s = state

    // The song clock, read only while drawing (and by derived states), so frames don't recompose the screen.
    val time = remember { mutableDoubleStateOf(0.0) }
    val nowTick = remember { mutableDoubleStateOf(System.currentTimeMillis() / 1000.0) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { }
            val st = client.state.value
            time.doubleValue = stage.position() + (st?.offset ?: 0.0)
        }
    }
    LaunchedEffect(Unit) { while (true) { nowTick.doubleValue = System.currentTimeMillis() / 1000.0; delay(250) } }

    val badges = remember { mutableStateListOf<Badge>() }
    val cheers = remember { mutableStateListOf<Cheer>() }
    var dial by remember { mutableStateOf("") }
    var score by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    fun badge(icon: String, name: String, value: String) {
        val b = Badge(System.nanoTime(), icon, name, value)
        badges.removeAll { it.name == name }
        badges.add(b)
        if (badges.size > 3) badges.removeAt(0)
        scope.launch { delay(2600); badges.remove(b) }
    }

    // Changes from a remote show as a badge, as on the web TV.
    var previous by remember { mutableStateOf<RoomState?>(null) }
    LaunchedEffect(s?.revision) {
        val p = previous; val n = s
        previous = n
        if (p == null || n == null) return@LaunchedEffect
        fun pct(v: Double) = "${(v * 100).roundToInt()}%"
        if (abs(p.music - n.music) > 1e-6) badge("♫", "Music", pct(n.music))
        if (abs(p.vocal - n.vocal) > 1e-6) badge("🎤", "Vocals", pct(n.vocal))
        if (p.speed != n.speed) badge("⏱", "Speed", pct(n.speed))
        if (p.key != n.key) badge("♯", "Key", if (n.key == 0) "Original" else "${if (n.key > 0) "+" else "−"}${abs(n.key)}")
        if (abs(p.offset - n.offset) > 1e-6) badge("↔", "Lyric timing", "${if (n.offset > 0) "+" else if (n.offset < 0) "−" else ""}${"%.1f".format(abs(n.offset))}s")
        if (p.lyricScale != n.lyricScale) badge("A", "Lyric size", pct(n.lyricScale))
        if (p.videoMode != n.videoMode) badge("▶", "Video", n.videoMode.replaceFirstChar { it.uppercase() })
        if (p.lyricMode != n.lyricMode) badge("≡", "Lyrics", mapOf("two" to "Two lines", "scroll" to "Scrolling", "off" to "Off")[n.lyricMode] ?: n.lyricMode)
        if (p.guide != n.guide) GUIDE_BADGES[n.guide]?.let { badge(it.first, "Pronunciation", it.second) }
        // Queue changes pop up too.
        val before = p.upcoming.associateBy { it.key }
        for (i in n.upcoming) {
            val old = before[i.key]
            if (old == null && p.current?.key != i.key) badge("+", "Queued", i.title)
            else if (old != null && old.status != "error" && i.status == "error") badge("!", "Couldn’t prepare", i.title)
        }
        val now = n.upcoming.map { it.key }.toSet()
        for (i in p.upcoming) if (i.key !in now && n.current?.key != i.key) badge("−", "Removed", i.title)
    }
    LaunchedEffect(Unit) {
        var first = true
        stage.volume.collect { v -> if (!first) badge("🔊", "Volume", "$v%"); first = false }
    }
    LaunchedEffect(Unit) {
        client.events.collect { e ->
            when (e.type) {
                "react" -> { val c = Cheer(System.nanoTime(), e.value, Random.nextFloat() * 0.6f + 0.2f); cheers.add(c); scope.launch { delay(3200); cheers.remove(c) } }
                "dial" -> dial = e.value
                "reserved" -> dial = ""
            }
        }
    }
    LaunchedEffect(dial) { if (dial.isNotEmpty()) { delay(8000); dial = "" } }
    LaunchedEffect(Unit) {
        stage.scored.collect {
            val r = Random.nextDouble()
            score = if (r < .03) 100 else if (r < .6) 85 + Random.nextInt(15) else if (r < .85) 75 + Random.nextInt(10) else 60 + Random.nextInt(15)
            delay(10_000); score = null
        }
    }

    val classic = s?.theme == "classic"
    val current = s?.current
    val waiting = s != null && current != null && nowTick.doubleValue + (s.serverTime - s.receivedAt) < stage.startsAt(s)
    val sheet = remember(lyricsPair, current?.key) {
        val lines = lyricsPair?.takeIf { it.first == current?.key }?.second ?: emptyList()
        Sheet(lines)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(
        if (videoShown) Brush.linearGradient(listOf(Color.Black, Color.Black))
        else Brush.radialGradient(listOf(Color(0xFF293426), Color(0xFF141916), Color(0xFF111313)), Offset(1250f, 300f), 1800f))) {
        val w = maxWidth
        val edge = 36.dp
        // Video: the song's own, or the ambient loop on an empty stage.
        if (videoShown || (current == null && ambientShown)) {
            VideoLayer(stage.video, blur = current != null && s?.videoMode == "blur", modifier = Modifier.graphicsLayer { alpha = if (current == null) 0.35f else 1f })
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x99000000), 0.25f to Color.Transparent, 0.4f to Color.Transparent,
                0.7f to Color(0x99000000), 1f to Color(0xEE000000))))
        }

        if (s == null) {
            Connecting(link, client.server ?: "")
            return@BoxWithConstraints
        }

        if (classic) ClassicStrip(s, current, dial, nowTick.doubleValue, Modifier.align(Alignment.TopCenter))
        else if (current == null) Text(buildAnnotated("Zuo", "KTV"), style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Ink),
            modifier = Modifier.padding(edge))

        // ---- empty stage ----
        if (current == null) {
            val queued = s.upcoming.filter { it.status != "error" }
            val prepping = queued.firstOrNull { it.status != "ready" && it.status != "queued" } ?: queued.firstOrNull { it.status == "queued" }
            Column(Modifier.align(Alignment.Center).padding(horizontal = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (s.timeUp && classic) {
                    Text("시간 종료", style = TextStyle(fontSize = 63.sp, fontWeight = FontWeight.Black, color = Color(0xFFFFE033)))
                    Text("이용해 주셔서 감사합니다 · THANKS FOR SINGING", style = TextStyle(fontSize = 15.sp, color = Ink))
                    Text("Add time from the remote's 설정 to keep singing", style = TextStyle(fontSize = 13.sp, color = Muted), modifier = Modifier.padding(top = 16.dp))
                } else if (prepping != null) {
                    Text(prepStatus(prepping).uppercase(), style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, color = Lime))
                    Spacer(Modifier.height(10.dp))
                    Text(prepping.title, style = TextStyle(fontSize = 45.sp, fontWeight = FontWeight.Bold, color = Ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(prepping.artist, style = TextStyle(fontSize = 18.sp, color = Muted))
                    Spacer(Modifier.height(17.dp))
                    ProgressTrack(prepping.progress, Modifier.width(340.dp))
                    if (prepping.status == "queued") Text("Waiting for the song before it", style = TextStyle(fontSize = 12.sp, color = Muted), modifier = Modifier.padding(top = 10.dp))
                } else if (classic) {
                    Text("곡번호를 눌러 주세요", style = TextStyle(fontSize = 38.sp, fontWeight = FontWeight.Black, color = Ink))
                    Text("DIAL A SONG NUMBER ON THE REMOTE", style = TextStyle(fontSize = 13.sp, letterSpacing = 2.sp, color = Muted))
                    Spacer(Modifier.height(17.dp))
                    Lcd(dial.ifEmpty { "" }.padEnd(5, ' '), 45)
                } else {
                    Text(buildAnnotated("Pick a ", "song."), style = TextStyle(fontSize = 73.sp, fontWeight = FontWeight.Bold, color = Ink, letterSpacing = (-3).sp))
                }
                if (prepping == null && !(s.timeUp && classic)) {
                    Spacer(Modifier.height(25.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(25.dp)) {
                        Qr(remoteUrl, 160.dp)
                        Column {
                            Text("Scan to add songs", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink))
                            Text(remoteUrl, style = TextStyle(fontSize = 14.sp, color = Lime), modifier = Modifier.padding(vertical = 7.dp))
                            Text("Make sure you’re on the same Wi‑Fi as this TV", style = TextStyle(fontSize = 12.sp, color = Muted))
                        }
                    }
                }
            }
            QueueCard(s, prepping, Modifier.align(Alignment.TopEnd).padding(edge))
            if (prepping != null) Qr(remoteUrl, 91.dp, Modifier.align(Alignment.BottomEnd).padding(edge))
        }

        // ---- between songs ----
        if (current != null && waiting) {
            val left = (stage.startsAt(s) - (nowTick.doubleValue + s.serverTime - s.receivedAt)).coerceAtLeast(0.0)
            if (classic) ClassicBoard(s, current, left, Modifier.align(Alignment.Center))
            else UpNext(current, left, Modifier.align(Alignment.Center))
        }

        // ---- performance ----
        if (current != null && !waiting) {
            val hasVideo = videoShown
            val introEnd = if (sheet.firstLine >= 0) minOf(12.0, sheet.startOf(sheet.firstLine) - Sheet.COUNT_IN - 0.5) else 8.0
            val intro by remember(sheet) { derivedStateOf { introEnd >= 3 && time.doubleValue < introEnd } }
            AnimatedVisibility(intro, enter = fadeIn(), exit = fadeOut(tween(600)), modifier = Modifier.align(Alignment.Center)) {
                // The opening title card: a box about a third of the screen wide, the title wrapping on top, the singer below.
                Column(Modifier.widthIn(max = 380.dp).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (classic) current.number?.let { Lcd(it.toString(), 28) }
                    Text(current.title, style = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, color = Ink,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(if (classic) "원곡 ${current.artist}" else current.artist, style = TextStyle(fontSize = 21.sp, color = Muted,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    current.event?.let { EventTag(it, Modifier.padding(top = 10.dp), big = true) }
                }
            }
            if (!classic && !intro) Column(Modifier.align(Alignment.TopStart).padding(edge).widthIn(max = 420.dp)) {
                Text(current.artist.uppercase(), style = TextStyle(fontSize = 12.sp, letterSpacing = 2.sp, color = Lime, fontWeight = FontWeight.Bold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(current.title, style = TextStyle(fontSize = 22.sp, color = Ink.copy(alpha = 0.85f)), maxLines = 2, overflow = TextOverflow.Ellipsis)
                current.event?.let { EventTag(it, Modifier.padding(top = 6.dp)) }
            }
            val lyricsWidth = minOf(w * 0.9f, maxOf(w * 0.57f, 550.dp))
            Box(Modifier.align(if (hasVideo) Alignment.BottomCenter else Alignment.Center).padding(bottom = if (hasVideo) 76.dp else 0.dp).width(lyricsWidth)) {
                if (sheet.lines.isEmpty()) {
                    if (!intro) Text("No synced lyrics for this song. Pick some from the remote: Lyrics language…", style = TextStyle(fontSize = 24.sp, color = Muted),
                        modifier = Modifier.align(Alignment.Center))
                } else LyricsView(sheet, if (classic) "two" else s.lyricMode, s.guide, s.lyricScale, hasVideo, classic, time, lyricsWidth)
            }
            // The play/pause bar with the song clock shows only while settings are open.
            if (settingsOpen) BottomBar(s, current, time, Modifier.align(Alignment.BottomCenter))
            // Top right: what's next, with the QR code for joining just below it.
            Column(Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QueueCard(s, null, Modifier, pillOnly = true)
                Qr(remoteUrl, 96.dp)
            }
        }

        // ---- overlays ----
        Column(Modifier.align(Alignment.TopCenter).padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (b in badges) key(b.id) { BadgeView(b) }
        }
        for (c in cheers) key(c.id) { CheerView(c, maxHeight) }
        score?.let { ScoreView(it, Modifier.align(Alignment.Center)) }
        val banner = when {
            link == Link.LOST || link == Link.CONNECTING -> "Reconnecting to your PC…"
            link == Link.TAKEN_OVER -> "Another TV took over playback. Press OK to play here again."
            status.isNotEmpty() -> status
            serverError.isNotEmpty() -> serverError
            else -> ""
        }
        if (banner.isNotEmpty()) Text(banner, style = TextStyle(fontSize = 18.sp, color = Color(0xFFFFD2CC)),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = edge, bottom = 100.dp).clip(RoundedCornerShape(10.dp))
                .background(Color(0xCC1C211E)).padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

private fun buildAnnotated(a: String, b: String) = androidx.compose.ui.text.buildAnnotatedString {
    append(a)
    pushStyle(androidx.compose.ui.text.SpanStyle(color = Lime)); append(b); pop()
}

@Composable
private fun Connecting(link: Link, server: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Connecting to your PC", style = TextStyle(fontSize = 31.sp, fontWeight = FontWeight.Bold, color = Ink))
            Text(server, style = TextStyle(fontSize = 15.sp, color = Lime), modifier = Modifier.padding(8.dp))
            Text(if (link == Link.LOST) "Can’t reach the PC yet. Is ZuoKTV running there?" else "Press Back or Menu for settings",
                style = TextStyle(fontSize = 13.sp, color = Muted))
        }
    }
}

/** A live performance or event, under the song's name: a red "on air" dot, then "Live" or the event's name. */
@Composable
private fun EventTag(text: String, modifier: Modifier = Modifier, big: Boolean = false) {
    Row(modifier.clip(RoundedCornerShape(999.dp)).background(Color(0x33FFFFFF)).padding(horizontal = if (big) 12.dp else 9.dp, vertical = if (big) 5.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(if (big) 8.dp else 6.dp).clip(CircleShape).background(Color(0xFFFF4D4D)))
        Text(text, style = TextStyle(fontSize = if (big) 15.sp else 11.sp, color = Ink, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ProgressTrack(progress: Double?, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "busy")
    val slide by t.animateFloat(-0.3f, 1f, infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing)), label = "slide")
    Canvas(modifier.height(6.dp)) {
        drawRoundRect(Color(0xFF343A36), cornerRadius = CornerRadius(3.dp.toPx()))
        if (progress != null) drawRoundRect(Lime, size = Size(size.width * progress.toFloat().coerceIn(0f, 1f), size.height), cornerRadius = CornerRadius(3.dp.toPx()))
        else drawRoundRect(Lime, topLeft = Offset(size.width * slide, 0f), size = Size(size.width * 0.3f, size.height), cornerRadius = CornerRadius(3.dp.toPx()))
    }
}

@Composable
private fun QueueCard(s: RoomState, prepping: Item?, modifier: Modifier, pillOnly: Boolean = false) {
    val listed = s.upcoming.filter { it !== prepping && it.key != prepping?.key }
    if (listed.isEmpty()) return
    // The NEXT pill during a song is 75% of the old size; the queue card on the empty stage 70%.
    val k = if (pillOnly) 0.75f else 0.7f
    Column(modifier.widthIn(max = (380 * k).dp).clip(RoundedCornerShape((18 * k).dp)).background(Color(0xBF1C211E)).border(1.dp, Color(0x17FFFFFF), RoundedCornerShape((18 * k).dp))
        .padding(horizontal = (20 * k).dp, vertical = (14 * k).dp)) {
        if (pillOnly) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("NEXT  ", style = TextStyle(fontSize = (12 * k).sp, letterSpacing = 2.sp, color = Lime, fontWeight = FontWeight.Bold))
                Text(listed[0].title, style = TextStyle(fontSize = (18 * k).sp, color = Ink, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (listed.size > 1) Text("  +${listed.size - 1}", style = TextStyle(fontSize = (16 * k).sp, color = Muted))
            }
            return@Column
        }
        Text(if (prepping != null) "UP NEXT" else "QUEUE", style = TextStyle(fontSize = (12 * k).sp, letterSpacing = 2.sp, color = Lime, fontWeight = FontWeight.Bold))
        Spacer(Modifier.height((8 * k).dp))
        listed.take(3).forEachIndexed { n, i ->
            Row(Modifier.padding(vertical = (5 * k).dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${s.upcoming.indexOf(i) + 1}", style = TextStyle(fontSize = (16 * k).sp, color = Muted), modifier = Modifier.width((28 * k).dp))
                Column {
                    Text(i.title, style = TextStyle(fontSize = (18 * k).sp, color = Ink, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (i.status == "ready") i.artist else prepStatus(i), style = TextStyle(fontSize = (14 * k).sp, color = if (i.status == "error") Color(0xFFFFAAA2) else Muted), maxLines = 1)
                }
            }
        }
        if (listed.size > 3) Text("+${listed.size - 3} more", style = TextStyle(fontSize = (14 * k).sp, color = Muted))
    }
}

/** Who's up next, for a second between songs: half the size of the web TV's card. */
@Composable
private fun UpNext(item: Item, left: Double, modifier: Modifier) {
    var total by remember(item.key) { mutableDoubleStateOf(left) }
    if (left > total) total = left
    Row(modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xD91C211E)).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Thumb(item.id, Modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.widthIn(max = 280.dp)) {
            Text("UP NEXT", style = TextStyle(fontSize = 9.sp, letterSpacing = 2.sp, color = Lime, fontWeight = FontWeight.Bold))
            Text(item.title, style = TextStyle(fontSize = 26.sp, color = Ink, fontWeight = FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(item.artist, style = TextStyle(fontSize = 13.sp, color = Muted))
        }
        Canvas(Modifier.size(28.dp)) {
            drawCircle(Color(0xFF343A36), style = Stroke(3.dp.toPx()))
            drawArc(Lime, -90f, 360f * (if (total > 0) (left / total).toFloat() else 0f), false, style = Stroke(3.dp.toPx()))
        }
    }
}

@Composable
private fun BottomBar(s: RoomState, item: Item, time: State<Double>, modifier: Modifier) {
    val elapsed by remember(item.key) { derivedStateOf { clock(time.value - s.offset) } }
    Row(modifier.fillMaxWidth().background(Color(0x77000000)).padding(horizontal = 36.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(if (s.playing) "▶" else "❚❚", style = TextStyle(fontSize = 16.sp, color = Lime))
        Text(elapsed, style = TextStyle(fontSize = 15.sp, color = Muted, fontFamily = FontFamily.Monospace))
        Canvas(Modifier.weight(1f).height(4.dp)) {
            drawRect(Color(0xFF343A36))
            val p = ((time.value - s.offset) / maxOf(1.0, item.duration)).toFloat().coerceIn(0f, 1f)
            drawRect(Lime, size = Size(size.width * p, size.height))
        }
        Text(clock(item.duration), style = TextStyle(fontSize = 15.sp, color = Muted, fontFamily = FontFamily.Monospace))
        val specs = buildList {
            if (s.key != 0) add("Key ${if (s.key > 0) "+" else "−"}${abs(s.key)}")
            if (s.speed != 1.0) add("${(s.speed * 100).roundToInt()}%")
            add("Vocals ${(s.vocal * 100).roundToInt()}%")
        }
        Text(specs.joinToString("  ·  "), style = TextStyle(fontSize = 14.sp, color = Muted))
    }
}

@Composable
private fun BadgeView(b: Badge) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    AnimatedVisibility(shown, enter = fadeIn() + slideInVertically { -it }) {
        Row(Modifier.clip(RoundedCornerShape(999.dp)).background(Color(0xE61C211E)).border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(999.dp))
            .padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(b.icon, style = TextStyle(fontSize = 22.sp, color = Lime, fontWeight = FontWeight.Bold))
            Text(b.name, style = TextStyle(fontSize = 18.sp, color = Muted))
            Text(b.value, style = TextStyle(fontSize = 20.sp, color = Ink, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 520.dp))
        }
    }
}

@Composable
private fun CheerView(c: Cheer, height: androidx.compose.ui.unit.Dp) {
    val rise = remember { Animatable(0f) }
    LaunchedEffect(Unit) { rise.animateTo(1f, tween(3000, easing = LinearOutSlowInEasing)) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Text(c.emoji, style = TextStyle(fontSize = 84.sp), modifier = Modifier
            .offset(x = maxWidth * c.x, y = height - 140.dp - (height * 0.6f) * rise.value)
            .graphicsLayer { alpha = 1f - rise.value * rise.value; rotationZ = (c.x - 0.5f) * 40f * rise.value })
    }
}

@Composable
private fun ScoreView(score: Int, modifier: Modifier) {
    val tiers = listOf(Triple(100, "퍼펙트!!", "Perfect score!"), Triple(95, "앵콜곡!!", "What a voice! Encore!"), Triple(85, "훌륭해요!", "Great singing!"),
        Triple(75, "좋아요!", "Nice one!"), Triple(60, "힘내요!", "Keep going!"))
    val tier = tiers.first { score >= it.first }
    val roll = remember(score) { Animatable(0f) }
    LaunchedEffect(score) { roll.animateTo(1f, tween(1200, easing = FastOutSlowInEasing)) }
    Column(modifier.clip(RoundedCornerShape(32.dp)).background(Color(0xF0101418)).border(3.dp, Color(0xFFFF3EA5), RoundedCornerShape(32.dp)).padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("SCORE · 점수", style = TextStyle(fontSize = 22.sp, letterSpacing = 4.sp, color = Color(0xFF63DCFF), fontWeight = FontWeight.Bold))
        Text("${(score * roll.value).roundToInt()}", style = TextStyle(fontSize = 180.sp, fontWeight = FontWeight.Black, color = Color(0xFFFFE033)))
        Text(tier.second, style = TextStyle(fontSize = 54.sp, fontWeight = FontWeight.Black, color = Ink))
        Text(tier.third, style = TextStyle(fontSize = 24.sp, color = Muted))
    }
}

// ---- Classic theme ----

@Composable
fun Lcd(text: String, size: Int) {
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B1A10)).padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text(text, style = TextStyle(fontSize = size.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = Color(0xFFFF4D4D), letterSpacing = 6.sp))
    }
}

@Composable
private fun ClassicStrip(s: RoomState, current: Item?, dial: String, now: Double, modifier: Modifier) {
    Row(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xFF1B2A6B), Color(0xFF0C1336)))).padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Lcd((current?.number?.toString() ?: "").padStart(5, ' '), 26)
        Text(current?.let { "${it.title} - ${it.artist}" } ?: if (s.timeUp) "이용해 주셔서 감사합니다" else "노래를 선택해 주세요 · Pick a song",
            style = TextStyle(fontSize = 22.sp, color = Color.White, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (dial.isNotEmpty()) Lcd(dial, 26)
        Text("예약 ${s.upcoming.size.toString().padStart(2, '0')}", style = TextStyle(fontSize = 20.sp, color = Color(0xFFFFE033), fontWeight = FontWeight.Bold))
        s.roomEnds?.let { ends ->
            val left = (ends - (now + s.serverTime - s.receivedAt)).coerceAtLeast(0.0)
            Text("⏱${ceil(left / 60).toInt().toString().padStart(3, '0')}분", style = TextStyle(fontSize = 20.sp, color = if (left <= 300) Color(0xFFFF4D4D) else Color.White, fontWeight = FontWeight.Bold))
        }
        Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), style = TextStyle(fontSize = 20.sp, color = Color.White, fontFamily = FontFamily.Monospace))
    }
}

@Composable
private fun ClassicBoard(s: RoomState, current: Item, left: Double, modifier: Modifier) {
    val items = listOf(current) + s.upcoming.filter { it.status != "error" }.take(4)
    Column(modifier.widthIn(max = 1100.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xF00C1336)).border(2.dp, Color(0xFF63DCFF), RoundedCornerShape(20.dp)).padding(32.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("예약곡 RESERVED", style = TextStyle(fontSize = 30.sp, color = Color(0xFFFFE033), fontWeight = FontWeight.Black), modifier = Modifier.weight(1f))
            Lcd((s.upcoming.size + 1).toString().padStart(2, '0'), 26)
        }
        Spacer(Modifier.height(16.dp))
        items.forEachIndexed { n, i ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).background(if (n == 0) Color(0x33FFE033) else Color.Transparent).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Text(if (n == 0) "다음" else "${n + 1}", style = TextStyle(fontSize = 22.sp, color = Color.White, fontWeight = FontWeight.Bold), modifier = Modifier.width(60.dp))
                Lcd(i.number?.toString() ?: "-----", 22)
                Text("${i.title} · ${i.artist}", style = TextStyle(fontSize = 24.sp, color = Color.White), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (n == 0) Text("시작까지 ${ceil(left).toInt().toString().padStart(2, '0')}", style = TextStyle(fontSize = 22.sp, color = Color(0xFFFFE033), fontWeight = FontWeight.Bold))
            }
        }
    }
}
