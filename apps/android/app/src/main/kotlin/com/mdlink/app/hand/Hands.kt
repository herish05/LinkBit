package com.mdlink.app.hand

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import com.mdlink.app.App
import com.mdlink.app.Captures
import com.mdlink.app.openRef
import com.mdlink.app.screen.InputService
import com.mdlink.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** What is known about the hand in front of the phone. It holds points, never a picture. */
class HandView(val pose: Pose? = null, /** x and y as fractions of the picture, mirrored like a mirror. */ val points: FloatArray? = null, val tall: Float = 4 / 3f)

/** Grab on one device, drop on another, by hand. Twin of apps/desktop/src-tauri/src/hand.rs. */
object Hands {
    private class Hold(val peer: String, val name: String, val id: Long, val what: String) { val until = SystemClock.elapsedRealtime() + Wire.HOLD_SECONDS * 1000L }
    @Volatile private var hold: Hold? = null
    /** The request that brings what was dropped here. */
    @Volatile private var landing: Long? = null
    /** When this phone last picked something up. */
    @Volatile private var grabbed = 0L
    private val app get() = App.self

    val view = MutableStateFlow(HandView())
    /** While the practice screen is open: null, "", "held", "dropped", "wave" or "two". */
    val practice = MutableStateFlow<String?>(null)

    fun holding() = hold?.let { if (it.until < SystemClock.elapsedRealtime()) { hold = null; null } else it } != null

    @Volatile private var paused = false
    /** A page of this app needs the camera itself. */
    fun pause(on: Boolean) { paused = on; HandService.wake() }

    /** Whether the camera is needed right now. */
    fun needed(): Boolean {
        if (paused) return false
        val p = app.prefs.value
        return practice.value != null || p.hand && (holding() || p.handWatch && app.devices.value.any { it.connected })
    }
    fun more() = practice.value != null || app.prefs.value.handMore && !holding()

    fun onHold(e: Event.Hand) {
        if (e.id == 0L) {
            if (hold?.peer == e.from) { hold = null; HandMessage.hide() }
            return
        }
        if (!app.prefs.value.hand || !HandService.running) return
        // A computer beside this phone saw the same hand close. The phone goes first.
        if (SystemClock.elapsedRealtime() - grabbed < 2000) return
        val name = app.devices.value.find { it.row.id == e.from }?.name ?: "Your computer"
        hold = Hold(e.from, name, e.id, e.what)
        HandService.wake()
        HandMessage.show("$name holds a ${e.what.ifEmpty { "file" }}", "Hold your open hand over the phone to drop it here.", false, Wire.HOLD_SECONDS * 1000L, true)
    }

    fun onTaken(by: String) = HandMessage.gave(app.devices.value.find { it.row.id == by }?.name ?: "your computer")

    fun act(g: Gesture) {
        if (practice.value != null) {
            practice.value = when (g) { Gesture.GRAB -> "held"; Gesture.DROP -> "dropped"; Gesture.TWO -> "two"; else -> "wave" }
            return
        }
        when (g) {
            Gesture.GRAB -> grab()
            Gesture.DROP -> take()
            // As with a finger: a hand that goes left brings the next page.
            Gesture.LEFT, Gesture.RIGHT -> InputService.active?.perform(
                if (g == Gesture.LEFT) Msg.RemoteInput("swipe", .85f, .5f, .15f, .5f, 220) else Msg.RemoteInput("swipe", .15f, .5f, .85f, .5f, 220))
            Gesture.TWO -> app.getSystemService(AudioManager::class.java).run {
                dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)); dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            }
        }
    }

    private fun grab() {
        val s = InputService.active
        if (s == null || Build.VERSION.SDK_INT < 30) return HandMessage.show("Cannot read the screen", "Turn on “Control from computer” in Android’s accessibility settings.", false, 4000)
        grabbed = SystemClock.elapsedRealtime()
        HandMessage.aside { s.shot { picture, why ->
            if (picture == null) return@shot HandMessage.show("That did not work", why, false, 4000)
            HandMessage.lift(picture, Wire.HOLD_SECONDS * 1000L)
            app.scope.launch {
                try {
                    val f = Captures.fresh(app, "jpg")
                    f.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 93, it) }
                    if ((app.node.value?.grab(Captures.screen(app, f), "picture") ?: 0) == 0) HandMessage.show("Not connected", "No computer is there to take it.", false, 4000)
                } catch (e: Exception) { HandMessage.show("That did not work", e.message.orEmpty(), false, 4000) }
            }
        } }
    }

    private fun take() {
        val h = hold ?: return
        hold = null
        HandMessage.show("Dropping it here", "From ${h.name}", true, 20_000)
        app.scope.launch {
            // Locked until the number is known, because a small picture can arrive at once.
            try { synchronized(this@Hands) { landing = app.node.value?.take(h.peer, h.id) } } catch (e: Exception) { HandMessage.show("That did not work", e.message.orEmpty(), false, 4000) }
        }
    }

    fun onTransfer(t: TransferView) {
        if (t.outgoing || t.pull == null || !t.state.finished) return
        app.scope.launch {
            synchronized(this@Hands) { if (landing != t.pull) return@launch; landing = null }
            val ref = t.ref
            if (t.state != State.DONE || ref == null) return@launch HandMessage.show("It did not arrive", "Grab it again.", false, 4000)
            // Android lets an accessibility service open things while another app is in front.
            HandMessage.land(small(ref), t.name) { openRef(InputService.active ?: app, ref) }
        }
    }

    /** The picture that arrived, about as large as the screen, or null for another file. */
    private fun small(ref: String): Bitmap? = runCatching {
        android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(app.contentResolver, android.net.Uri.parse(ref))) { d, i, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val k = minOf(1f, 1400f / maxOf(i.size.width, i.size.height))
            d.setTargetSize((i.size.width * k).toInt().coerceAtLeast(1), (i.size.height * k).toInt().coerceAtLeast(1))
        }
    }.getOrNull()

    fun failed(why: String): Boolean = synchronized(this) {
        if (landing == null) return false
        landing = null
        HandMessage.show("That did not work", why, false, 4000)
        true
    }

    fun start(c: Context) { if (app.prefs.value.hand || practice.value != null) HandService.start(c) }
    fun stop(c: Context) { hold = null; HandMessage.hide(); c.stopService(Intent(c, HandService::class.java)) }
}
