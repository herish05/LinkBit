package com.mdlink.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mdlink.app.App
import com.mdlink.app.hand.HandService
import com.mdlink.app.hand.HandShape
import com.mdlink.app.hand.Hands
import com.mdlink.app.screen.InputService
import com.mdlink.core.Pose
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }

/** [closed] from 0, open, to 1, a fist. */
@Composable
fun HandArt(closed: Float, modifier: Modifier, fill: Color = C.text, gap: Color = C.surface) = Box(modifier.drawBehind {
    scale(size.width / 100, size.height / 100, Offset.Zero) { drawIntoCanvas { HandShape.draw(it.nativeCanvas, paint, HandShape.mix(closed), 1f, fill.toArgb(), gap.toArgb()) } }
})

private fun ease(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** A hand takes a picture from the phone, carries it over and lets go. The desktop app shows the same. */
@Composable
fun GrabDemo(modifier: Modifier = Modifier) {
    val moving = LocalContext.current.let { c -> remember { android.provider.Settings.Global.getFloat(c.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0 } }
    val run = rememberInfiniteTransition(label = "grab").animateFloat(0f, 1f, infiniteRepeatable(tween(4600, easing = LinearEasing)), label = "t")
    val t = if (moving) run.value else .5f
    val close = ease((t - .16f) / .07f) - ease((t - .62f) / .07f); val move = ease((t - .28f) / .3f); val land = ease((t - .64f) / .1f); val out = ease((t - .9f) / .08f); val come = ease(t / .1f)
    BoxWithConstraints(modifier.fillMaxWidth().height(168.dp).stage(C)) {
        PhoneArt(true, Modifier.padding(start = 26.dp, top = 22.dp).height(124.dp)) {
            Box(Modifier.size(34.dp).scale(1 - .12f * close * (1 - move)).alpha(1 - .75f * close * (1 - move)).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = .28f)), Alignment.Center) { Glyph(Icons.Image, Color.White, 18) }
        }
        ComputerArt(true, Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 26.dp).width(158.dp)) {
            Box(Modifier.size(62.dp, 48.dp).scale(1.5f - .5f * land).alpha(land * (1 - out)).clip(RoundedCornerShape(7.dp)).background(Color.White.copy(alpha = .28f)), Alignment.Center) { Glyph(Icons.Image, Color.White, 20) }
        }
        val from = 46.dp; val to = maxWidth - 126.dp
        Box(Modifier.offset(from + (to - from) * move, 58.dp + 24.dp * (1 - come) - 16.dp * sin(move * PI.toFloat())).alpha(come * (1 - out))) {
            if (close > .5f && land < .1f) Box(Modifier.size(30.dp).rotate(-9f).clip(RoundedCornerShape(8.dp)).background(C.primary), Alignment.Center) { Glyph(Icons.Image, C.onPrimary, 17) }
            HandArt(close, Modifier.padding(6.dp).size(78.dp))
        }
    }
}

@Composable
fun HandInvite(app: App, open: () -> Unit) {
    val on = app.prefs.collectAsState().value.hand
    if (on) Panel(onClick = open) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HandArt(0f, Modifier.size(40.dp), C.link)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) { Text("Hand gestures are on", style = Type.item); Text("Close your hand to pick up the screen.", color = C.muted, style = Type.small) }
            Glyph(Icons.ChevronRight, C.muted)
        }
    } else Panel(onClick = open) {
        GrabDemo()
        Spacer(Modifier.height(16.dp))
        Text("Grab it here, drop it there", style = Type.section)
        Text("Close your hand in front of the phone to pick up what it shows. Open your hand at your computer, and it is there.", color = C.muted, style = Type.body)
    }
}

@Composable
fun HandScreen(app: App, back: () -> Unit) {
    val c = LocalContext.current
    val p by app.prefs.collectAsState()
    val reads by InputService.on.collectAsState()
    var camera by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    fun save(n: com.mdlink.app.Prefs) = app.act({ if (n.hand || Hands.practice.value != null) HandService.start(c) else Hands.stop(c) }) { kotlinx.coroutines.runBlocking { app.prefStore.save(n); app.prefs.value = n } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        camera = it
        if (it) save(p.copy(hand = true)) else app.notice("PERMISSION_DENIED", "The camera is off for this app. Allow it in Android’s settings for LinkBit.")
    }
    val old = android.os.Build.VERSION.SDK_INT < 30
    Page {
        item { BackTitle("Hand gestures", back) }
        item { if (camera && p.hand) Practice(app) else GrabDemo() }
        item {
            Panel {
                Toggle("Grab and drop by hand", "Hold an open hand in front of the phone, then close it. The phone picks up what is on its screen. Open your hand at your computer to drop it there.", p.hand && camera) { on ->
                    if (on && !camera) ask.launch(Manifest.permission.CAMERA) else save(p.copy(hand = on))
                }
                if (old) Text("Android 11 or later is needed to pick up this phone’s screen. Dropping here works.", color = C.warn, style = Type.small)
            }
        }
        if (!reads && !old) item {
            PermissionCard(Icons.Image, "Let it read the screen", "One more step. Turn on “Control from computer” in Android’s accessibility settings. LinkBit then takes a picture of the screen only when you close your hand.", "Open settings") {
                c.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        if (p.hand && camera) item {
            Panel {
                Toggle("Always ready to grab", "The front camera looks for your hand while the phone is unlocked and connected. It uses some battery. When off, it looks only while your computer sees your hand or holds something.", p.handWatch) { save(p.copy(handWatch = it, handMore = it && p.handMore)) }
                Toggle("Wave and pause", "Wave left or right to turn pages, photos and videos without touching. Hold up two fingers to pause or play.", p.handMore && p.handWatch) { save(p.copy(handMore = it, handWatch = it || p.handWatch)) }
            }
        }
        item { Text("Your hand is read on this phone. Camera pictures are not saved and not sent. Android shows a green dot while the camera is on.", Modifier.padding(horizontal = 4.dp), color = C.muted, style = Type.small) }
    }
}

/** Shows how the hand is read. Nothing is picked up or sent while it is open. */
@Composable
private fun Practice(app: App) {
    val c = LocalContext.current
    val v by Hands.view.collectAsState()
    val done by Hands.practice.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        Hands.practice.value = ""
        HandService.start(c); HandService.wake()
        onPauseOrDispose { Hands.practice.value = null }
    }
    val held = done == "held"
    val grow by animateFloatAsState(if (held) 1f else .84f, spring(.5f, 500f), label = "held")
    Panel {
        val fill = if (v.pose == Pose.FIST) C.primary else C.cool
        val gap = C.raised
        val said = when { v.points == null -> "No hand in view"; v.pose == Pose.FIST -> "Your hand: closed"; v.pose == Pose.OPEN -> "Your hand: open"; else -> "Your hand" }
        Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(16.dp)).background(C.raised).semantics { contentDescription = said }.drawBehind {
            val at = v.points ?: return@drawBehind
            // The whole picture fits, in its own shape.
            val h = size.height; val w = h / v.tall; val x = (size.width - w) / 2
            val q = FloatArray(42) { if (it % 2 == 0) x + at[it] * w else at[it] * h }
            drawIntoCanvas { HandShape.draw(it.nativeCanvas, paint, q, hypot(q[0] - q[18], q[1] - q[19]) / 34, fill.toArgb(), gap.toArgb()) }
        }, Alignment.Center) { if (v.points == null) HandArt(0f, Modifier.size(64.dp).alpha(.35f), C.muted, C.raised) }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).scale(grow).rotate(if (held) -8f else 0f).clip(RoundedCornerShape(14.dp)).background(if (held) C.primary else if (done == "dropped") C.cool else C.raised), Alignment.Center) {
                Glyph(Icons.Image, if (held) C.onPrimary else if (done == "dropped") C.bg else C.muted, 24)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(when {
                    held -> "You are holding it. Now open your hand."
                    done == "dropped" -> "Dropped. That is all there is to it."
                    done == "wave" -> "That was a wave."
                    done == "two" -> "Two fingers: pause or play."
                    v.points != null -> "Hold your hand open and still, then close it."
                    else -> "Show your open hand to the front camera."
                }, style = Type.item)
                Text("Practice. Nothing is sent from this page.", color = C.muted, style = Type.small)
            }
        }
    }
}
