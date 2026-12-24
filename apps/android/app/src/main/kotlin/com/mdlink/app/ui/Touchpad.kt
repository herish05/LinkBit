package com.mdlink.app.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mdlink.app.App
import com.mdlink.core.Msg
import com.mdlink.core.Typing

/** This phone as the computer's touchpad, keyboard and slide remote. */
@Composable
fun TouchpadScreen(app: App, slides: Boolean, back: () -> Unit) {
    val to = app.devices.collectAsState().value.firstOrNull { it.connected && it.row.kind == "desktop" }
    val state = app.pointer.collectAsState().value[to?.row?.id]
    var tab by rememberSaveable { mutableStateOf(if (slides) "slides" else "pad") }
    var silent by remember { mutableStateOf(false) }
    fun send(m: Msg.Pointer) { to?.let { app.point(it.row.id, m) } }
    fun ask() { app.pointer.value -= to?.row?.id.orEmpty(); send(Msg.Pointer("start")) }
    // Asked again after each reconnection; the computer remembers the answer.
    LaunchedEffect(to?.row?.id) { silent = false; if (to != null) { ask(); kotlinx.coroutines.delay(4000); silent = true } }
    val view = LocalView.current
    DisposableEffect(to?.row?.id) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false; send(Msg.Pointer("stop")) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding().padding(top = 8.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.ChevronLeft, "Back", C.text, back)
            Title("Touchpad", Modifier.weight(1f))
            if (to != null) Text(to.name, color = C.muted, style = Type.small, maxLines = 1)
        }
        when {
            to == null -> Panel { Empty(Icons.WifiOff, "No computer is connected", "Open LinkBit on the computer first.") }
            state == "allowed" -> {
                Choice(listOf("pad" to "Touchpad", "slides" to "Slides"), tab) { tab = it }
                if (tab == "slides") Slides(Modifier.weight(1f), ::send) else { Pad(Modifier.weight(1f), ::send); Keys(::send) }
            }
            state == "denied" -> Panel { Empty(Icons.MousePointer2, "Not allowed on ${to.name}", "Someone there chose “Not now”.", "Ask again") { ask() } }
            state == "unsupported" -> Panel { Empty(Icons.MousePointer2, "${to.name} does not support this", "On Linux, log out, choose an “Xorg” or “X11” session on the login screen, and log in again.") }
            state == null && silent -> Panel { Empty(Icons.MousePointer2, "No answer from ${to.name}", "Install the newest LinkBit on the computer, then try again.", "Try again") { ask() } }
            else -> Panel { Empty(Icons.MousePointer2, "Look at ${to.name}", "It asks whether this phone may move the mouse and type. Choose Allow there. You do this once.") }
        }
    }
}

@Composable
private fun Pad(modifier: Modifier, send: (Msg.Pointer) -> Unit) {
    val view = LocalView.current
    fun tick() { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(CardRadius)).background(C.surface).semantics { contentDescription = "Touchpad" }.pointerInput(Unit) {
        var lastTap = 0L
        var lastAt = Offset.Zero
        val slop = 9.dp.toPx()
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            val start = first.uptimeMillis
            // Tap, then hold and move: drags, or selects text.
            val drag = start - lastTap < 280 && (first.position - lastAt).getDistance() < 48.dp.toPx()
            if (drag) send(Msg.Pointer("down"))
            var fingers = 1
            var path = 0f
            var going = false
            var end = start
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Main)
                    val on = e.changes.filter { it.pressed && it.previousPressed }
                    fingers = maxOf(fingers, e.changes.count { it.pressed })
                    end = e.changes.maxOf { it.uptimeMillis }
                    if (e.changes.none { it.pressed }) break
                    if (on.isNotEmpty()) {
                        val d = on.fold(Offset.Zero) { a, c -> a + c.positionChange() } / on.size.toFloat()
                        path += d.getDistance()
                        if (!going && path > slop) going = true
                        if (going && d != Offset.Zero) {
                            val dp = d / density
                            if (fingers >= 2) { if (on.size >= 2) send(Msg.Pointer("scroll", -dp.x * 1.6f, -dp.y * 1.6f)) }
                            else {
                                // Slow is exact, fast covers the whole screen.
                                val ms = on.maxOf { it.uptimeMillis - it.previousUptimeMillis }.coerceAtLeast(1)
                                val gain = 1.1f + (dp.getDistance() / ms * 1.5f).coerceAtMost(3.4f)
                                send(Msg.Pointer("move", dp.x * gain, dp.y * gain))
                            }
                        }
                    }
                    e.changes.forEach { it.consume() }
                }
            } finally { if (drag) send(Msg.Pointer("up")) }
            if (!going && end - start < 260) {
                tick()
                if (fingers >= 2) send(Msg.Pointer("right"))
                else if (!drag) { send(Msg.Pointer("click")); lastTap = end; lastAt = first.position }
            }
        }
    }, Alignment.BottomCenter) {
        Text("Tap to click, two fingers to scroll\nTwo-finger tap for the right button\nTap, then hold to drag", Modifier.padding(20.dp), color = C.muted, style = Type.small, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Keys(send: (Msg.Pointer) -> Unit) {
    var text by remember { mutableStateOf("") }
    fun key(k: String) = send(Msg.Pointer("key", text = k))
    OutlinedTextField(
        text, { new ->
            val (gone, more) = Typing.change(text, new)
            repeat(gone) { key("backspace") }
            if (more.isNotEmpty()) send(Msg.Pointer("text", text = more))
            text = new
        }, Modifier.fillMaxWidth(), placeholder = { Text("Type here, it appears on the computer", color = C.muted, style = Type.body, maxLines = 1) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { key("enter"); text = "" }),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for ((label, k) in listOf("Esc" to "escape", "Tab" to "tab", "Copy" to "ctrl+c", "Paste" to "ctrl+v", "Undo" to "ctrl+z", "Volume +" to "louder", "Volume −" to "quieter"))
            QuietButton(label) { if (k == "escape" || k == "tab") text = ""; key(k) }
        for ((icon, name, k) in listOf(Triple(Icons.ArrowLeft, "Left", "left"), Triple(Icons.ArrowUp, "Up", "up"), Triple(Icons.ArrowDown, "Down", "down"), Triple(Icons.ArrowRight, "Right", "right")))
            Box(Modifier.size(50.dp).clip(RoundedCornerShape(ControlRadius)).background(C.raised).clickable(onClickLabel = name, role = Role.Button) { key(k) }, Alignment.Center) { Glyph(icon, label = name) }
    }
}

@Composable
private fun Slides(modifier: Modifier, send: (Msg.Pointer) -> Unit) {
    val view = LocalView.current
    fun key(k: String) { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); send(Msg.Pointer("key", text = k)) }
    @Composable
    fun Big(label: String, icon: ImageVector, main: Boolean, m: Modifier, k: String) = Column(
        m.fillMaxWidth().clip(RoundedCornerShape(CardRadius)).background(if (main) C.primary else C.surface).clickable(role = Role.Button) { key(k) }, Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Glyph(icon, if (main) C.onPrimary else C.text, if (main) 56 else 34); Spacer(Modifier.height(8.dp))
        Text(label, color = if (main) C.onPrimary else C.text, style = if (main) Type.hero else Type.section)
    }
    // Large enough to hit without looking.
    Column(modifier, Arrangement.spacedBy(12.dp)) {
        Big("Next", Icons.ArrowRight, true, Modifier.weight(1.9f), "right")
        Big("Back", Icons.ArrowLeft, false, Modifier.weight(1f), "left")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Start", Icons.Play, Modifier.weight(1f)) { key("f5") }
            QuietButton("Black", Icons.Square, Modifier.weight(1f)) { key("b") }
            QuietButton("End", Icons.X, Modifier.weight(1f)) { key("escape") }
        }
    }
}
