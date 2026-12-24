package com.mdlink.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mdlink.core.State
import com.mdlink.core.TransferView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Two lights that meet: the computer's is cool, the phone's is warm. The desktop app draws the same. */
fun Modifier.stage(p: Palette) = clip(RoundedCornerShape(28.dp)).background(p.surface).drawBehind {
    drawRect(Brush.radialGradient(listOf(p.stageCool, p.stageCool.copy(alpha = 0f)), Offset(0f, size.height), size.width * .85f))
    drawRect(Brush.radialGradient(listOf(p.stageWarm, p.stageWarm.copy(alpha = 0f)), Offset(size.width, size.height), size.width * .8f))
}

private val Ink = Color(0xFF0C0C0E)
private val Paper = Color(0xFFF6F4F0)
private val Off = Color(0xFF242429)

@Composable
fun ComputerArt(on: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit = {}) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Box(
        Modifier.fillMaxWidth(.87f).aspectRatio(1.55f).clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)).background(Ink)
            .border(1.dp, Color.White.copy(alpha = .15f), RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)).padding(5.dp)
            .clip(RoundedCornerShape(5.dp)).background(if (on) Brush.linearGradient(listOf(Color(0xFF2B6F9F), Color(0xFF143A56))) else Brush.linearGradient(listOf(Off, Off))),
        Alignment.Center, content = content,
    )
    Box(Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(2.dp, 2.dp, 9.dp, 9.dp)).background(Brush.verticalGradient(listOf(Color(0xFFD3D5D8), Color(0xFF8B8E94)))))
}

@Composable
fun PhoneArt(on: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit = {}) = Box(
    modifier.aspectRatio(.485f).clip(RoundedCornerShape(16.dp)).background(Ink).border(1.dp, Color.White.copy(alpha = .2f), RoundedCornerShape(16.dp)).padding(4.dp)
        .clip(RoundedCornerShape(12.dp)).background(if (on) Brush.verticalGradient(listOf(Color(0xFFE2602A), Color(0xFF7C2A10))) else Brush.linearGradient(listOf(Off, Off))),
    Alignment.Center,
) {
    content()
    Box(Modifier.align(Alignment.TopCenter).padding(top = 5.dp).size(5.dp).background(Color.Black.copy(alpha = .8f), CircleShape))
}

/** List-size drawings of the same devices. */
@Composable
fun MiniDevice(kind: String, on: Boolean) = Box(Modifier.size(48.dp), Alignment.Center) {
    if (kind == "phone") PhoneArt(on, Modifier.height(44.dp)) else ComputerArt(on, Modifier.width(48.dp))
}

/** The connection. Files travel the way the data does, and only while it really moves. */
@Composable
private fun Beam(on: Boolean, sending: Boolean?, waiting: Boolean, modifier: Modifier) {
    val c = C
    val drawn by animateFloatAsState(if (on) 1f else 0f, tween(700), label = "link")
    // Read inside the drawing block only, so a frame redraws this line and recomposes nothing.
    val phase = if (sending == null && !waiting) null else rememberInfiniteTransition(label = "beam").animateFloat(0f, 1f, infiniteRepeatable(tween(if (waiting) 1500 else 700, easing = LinearEasing)), label = "files")
    Box(modifier.height(44.dp).drawBehind {
        val y = size.height / 2
        if (drawn < 1f) drawLine(c.muted.copy(alpha = .6f), Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 7.dp.toPx())))
        if (drawn > 0f) drawLine(Brush.horizontalGradient(listOf(c.cool, c.primary)), Offset(size.width * (1 - drawn), y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round)
        val p = phase?.value ?: return@drawBehind
        if (waiting) {
            // One slow pulse towards the computer: it has been asked and has not answered yet.
            drawCircle(c.primary.copy(alpha = 1 - p), 5.dp.toPx() + 7.dp.toPx() * p, Offset(size.width * (1 - p), y))
            return@drawBehind
        }
        for (k in 0..2) {
            val f = (k + p) / 3
            val x = size.width * if (sending!!) 1 - f else f
            // Small at both ends and full size in the middle, as if leaving one screen and entering the other.
            val grow = kotlin.math.sin(f * Math.PI).toFloat()
            val w = 17.dp.toPx() * (.35f + .65f * grow); val h = w * 1.25f
            val top = Offset(x - w / 2, y - h / 2 - 6.dp.toPx() * grow)
            drawRoundRect(if (sending) c.primary else c.cool, top, Size(w, h), CornerRadius(w * .24f), alpha = (grow * 2.4f).coerceAtMost(1f))
            for (l in 1..2) drawLine(Color(0xFF1F0B00).copy(alpha = .6f * grow), Offset(top.x + w * .26f, top.y + h * (.3f + l * .18f)), Offset(top.x + w * .74f, top.y + h * (.3f + l * .18f)), 1.5.dp.toPx())
        }
    })
}

/** The receiving screen fills up. */
@Composable
private fun BoxScope.Level(percent: Int) {
    val f by animateFloatAsState(percent / 100f, tween(400), label = "level")
    Box(Modifier.matchParentSize().drawBehind { drawRect(Color.White.copy(alpha = .22f), Offset(0f, size.height * (1 - f)), Size(size.width, size.height * f)) })
}

/** The tick appears on the device that now has the file. */
@Composable
private fun BoxScope.Arrived(show: Boolean) = AnimatedVisibility(show, Modifier.matchParentSize(), fadeIn(tween(160)), fadeOut(tween(260))) {
    val pop = remember { Animatable(0f) }
    val tick = remember { Animatable(0f) }
    val ring = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { pop.animateTo(1f, spring(.5f, 500f)) }
        launch { delay(160); tick.animateTo(1f, tween(320)) }
        ring.animateTo(1f, tween(1000))
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF0F6B45)).drawBehind {
        val r = minOf(size.width, size.height) * .27f
        drawCircle(Color.White.copy(alpha = .4f * (1 - ring.value)), r * (1 + ring.value * 1.1f))
        drawCircle(Color.White, r * pop.value)
        val path = Path().apply { moveTo(center.x - r * .45f, center.y + r * .02f); lineTo(center.x - r * .1f, center.y + r * .36f); lineTo(center.x + r * .48f, center.y - r * .32f) }
        val m = PathMeasure().apply { setPath(path, false) }
        val part = Path().also { m.getSegment(0f, m.length * tick.value, it, true) }
        drawPath(part, Color(0xFF0F6B45), style = Stroke(r * .2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    })
}

/** What the picture shows: a running transfer, one that waits for an answer, or one that has just arrived. */
class Motion(val percent: Int? = null, val sending: Boolean? = null, val waiting: Boolean = false, val arrived: Boolean? = null)

@Composable
fun rememberMotion(transfers: List<TransferView>, peer: String?): Motion {
    val now = transfers.firstOrNull { it.state == State.ACTIVE && it.peer == peer }
    val seen = remember { mutableSetOf<String>() }
    var done by remember { mutableStateOf<TransferView?>(null) }
    LaunchedEffect(transfers) {
        for (t in transfers) if (!t.state.finished) seen += t.id else if (seen.remove(t.id) && t.state == State.DONE && t.peer == peer) done = t
    }
    LaunchedEffect(done?.id) { if (done != null) { delay(2800); done = null } }
    val waiting = transfers.any { it.outgoing && it.state == State.WAITING && it.peer == peer }
    return Motion(now?.let { if (it.total == 0L) 0 else (it.done * 100 / it.total).toInt() }, now?.outgoing, now == null && waiting, done?.outgoing)
}

/** This phone, the computer and the link between them, showing their real state. */
@Composable
fun DeviceStage(title: String, name: String?, line: String, on: Boolean, usb: Boolean, live: Boolean = false, motion: Motion = Motion(), modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.fillMaxWidth().stage(C).padding(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            ComputerArt(on, Modifier.weight(1.75f)) {
                if (motion.sending == true) Level(motion.percent ?: 0)
                if (motion.percent != null) Text("${motion.percent}%", color = Paper, style = Type.figure)
                else if (live) Text("Live", color = Paper, style = Type.section)
                else Glyph(if (name == null) Icons.QrCode else Icons.Monitor, Paper.copy(alpha = if (on) 1f else .6f), 26)
                Arrived(motion.arrived == true)
            }
            Beam(on, motion.sending, motion.waiting, Modifier.weight(1f).padding(horizontal = 8.dp))
            PhoneArt(true, Modifier.weight(.68f)) {
                if (motion.sending == false) Level(motion.percent ?: 0)
                if (on) Glyph(if (usb) Icons.Usb else Icons.Wifi, Paper, 20)
                Arrived(motion.arrived == false)
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(title, style = Type.hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        AnimatedContent(line, transitionSpec = { (fadeIn(tween(220)) + slideInVertically { it / 2 }) togetherWith fadeOut(tween(120)) }, contentKey = { it.substringBefore(',') }, label = "line") { Text(it, style = Type.body, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        actions()
    }
}
