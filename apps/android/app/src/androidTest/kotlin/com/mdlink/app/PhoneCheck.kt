package com.mdlink.app

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.mdlink.core.Gestures
import com.mdlink.core.Pose
import java.io.File
import kotlin.math.abs

/** Camera and scanner on a real phone, by pressing the real buttons. Pictures it takes are deleted, not kept or sent. */
class PhoneCheck : Instrumentation() {
    private val said = StringBuilder()
    private var bad = 0
    private val app get() = targetContext.applicationContext as App
    private fun ok(name: String, yes: Boolean, more: Any = "") { if (!yes) bad++; said.append("\n${if (yes) "PASS" else "FAIL"} $name $more") }

    /** `-e quiet 1` opens no screen, so the phone can be in use. */
    private var quiet = false
    override fun onCreate(b: Bundle?) { super.onCreate(b); quiet = b?.getString("quiet") != null; start() }

    override fun onStart() {
        super.onStart()
        val dir = File(targetContext.filesDir, "captures").apply { mkdirs() }
        val before = dir.list().orEmpty().toSet()
        try { hands(); messages(); drawnPage(); if (!quiet) { photo(); scan() } } catch (e: Throwable) { ok("no exception", false, e.stackTraceToString().take(1500)) }
        app.capture.value = null; app.shared.value = null
        dir.listFiles()?.filter { it.name !in before }?.forEach { it.delete() }
        finish(if (bad == 0) Activity.RESULT_OK else 1, Bundle().apply { putString("stream", "$said\n$bad failed\n") })
    }

    /** The same sample hands as the desktop test, in every way the camera can deliver them. */
    /** Draws the messages of the hand into pictures, without showing anything on the phone. */
    private fun messages() {
        val type = Class.forName("com.mdlink.app.hand.HandMessage\$Board")
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        fun <T> onMain(f: () -> T): T { val t = java.util.concurrent.FutureTask(f); main.post(t); return t.get() }
        val board = onMain { type.declaredConstructors.first { it.parameterCount == 2 }.apply { isAccessible = true }.newInstance(targetContext, { _: Any? -> }) as android.view.View }
        fun call(name: String, vararg a: Any?) = onMain { type.declaredMethods.first { it.name == name && it.parameterCount == a.size }.apply { isAccessible = true }.invoke(board, *a) }
        onMain { board.layout(0, 0, 1080, 2400) }
        val screen = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3A7D5C.toInt()) }
        fun draw(name: String, ms: Long) {
            var b = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            val end = SystemClock.uptimeMillis() + ms
            while (true) {
                b.eraseColor(0xFF808890.toInt()); onMain { board.draw(android.graphics.Canvas(b)) }
                if (SystemClock.uptimeMillis() > end) break
                Thread.sleep(16)
            }
            java.io.File(targetContext.cacheDir, "message_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
            // The card is dark and near the top.
            ok("draws $name", b.getPixel(540, 170) != 0xFF808890.toInt())
        }
        call("follow", .4f, false); draw("seen", 500)
        call("lift", screen, 30_000L); draw("lifting", 90); draw("held", 1200)
        call("gave", "Latitude"); draw("given", 900)
        call("land", screen, "Computer screen.png", { }); draw("landing", 150)
    }
    private fun hands() {
        val eye = com.mdlink.app.hand.Eye(targetContext)
        val want = mapOf("open" to Pose.OPEN, "fist" to Pose.FIST, "victory" to Pose.TWO, "pointing_up" to Pose.OTHER, "thumb_up" to Pose.FIST)
        var ms = 0L; var looks = 0
        for ((name, pose) in want) for (turn in listOf(0, 90, 180, 270)) {
            val b = context.assets.open("$name.jpg").use { android.graphics.BitmapFactory.decodeStream(it) }
            // As the camera would deliver it: turned the other way, with `turn` still to be done.
            val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(-turn.toFloat()) }, true).copy(Bitmap.Config.ARGB_8888, false)
            val buf = java.nio.ByteBuffer.allocateDirect(r.byteCount).also { r.copyPixelsToBuffer(it) }
            val f = com.mdlink.app.hand.Frame(r.width, r.height, r.rowBytes, turn, buf)
            eye.look(f)
            val t = System.nanoTime()
            val hand = eye.look(f)
            ms += (System.nanoTime() - t) / 1_000_000; looks++
            val got = hand?.let { Gestures.pose(it.reach) }
            // Upright again, so the fingers of an open hand are above the wrist whatever the turn.
            if (got != pose || hand.at[25] > hand.at[1]) ok("reads $name turned $turn", false, "$got " + hand?.reach?.joinToString { "%.2f".format(it) })
        }
        ok("reads hands in all directions", true, "following a hand takes ${ms / looks} ms")
        val room = java.nio.ByteBuffer.allocateDirect(640 * 480 * 4).also { b -> repeat(640 * 480 * 4) { b.put(90) } }
        val none = com.mdlink.app.hand.Eye(targetContext)
        val t = System.nanoTime()
        ok("sees no hand in an empty room", none.look(com.mdlink.app.hand.Frame(640, 480, 640 * 4, 270, room)) == null, "${(System.nanoTime() - t) / 1_000_000} ms")
        eye.close(); none.close()
    }

    private fun drawnPage() {
        val w = 1500; val h = 2000
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val want = floatArrayOf(.18f, .15f, .84f, .12f, .9f, .86f, .11f, .83f)
        Canvas(b).apply {
            drawColor(Color.rgb(70, 50, 40))
            val sheet = Path().apply { moveTo(want[0] * w, want[1] * h); for (i in 1..3) lineTo(want[i * 2] * w, want[i * 2 + 1] * h); close() }
            // A shadow falls over the right side.
            drawPath(sheet, Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), 0f, Color.rgb(235, 230, 220), Color.rgb(165, 160, 150), Shader.TileMode.CLAMP) })
            val ink = Paint().apply { color = Color.rgb(30, 30, 50); textSize = 44f }
            for (y in 500..1500 step 100) drawText("Notes from the lesson, line $y", 380f, y.toFloat(), ink)
        }
        val f = Captures.fresh(targetContext, "jpg").also { Captures.save(b, it) }
        val photo = Captures.load(f, 2600)
        val c = Captures.corners(photo)
        ok("finds the page", c.indices.all { abs(c[it] - want[it]) < .02f }, c.joinToString { "%.2f".format(it) })
        val t = System.nanoTime()
        val p = Captures.page(photo, c, false)
        val ms = (System.nanoTime() - t) / 1_000_000
        val px = IntArray(p.width * p.height).also { p.getPixels(it, 0, p.width, 0, 0, p.width, p.height) }
        ok("paper is white, writing is dark", px.count { Color.green(it) > 245 } > px.size * .85 && px.any { Color.green(it) < 60 }, "${p.width}x${p.height} in $ms ms")
        val pages = List(2) { Captures.fresh(targetContext, "jpg").also { x -> Captures.save(p, x) } }
        val s = Captures.pdf(targetContext, pages)
        val bytes = app.files.open(s.ref, 0).use { it.readBytes() }
        ok("the PDF can be read for sending", bytes.size.toLong() == s.size && s.size > 1000, "${s.name} ${s.size}")
        targetContext.contentResolver.openFileDescriptor(Uri.parse(s.ref), "r")!!.use { d -> PdfRenderer(d).use { r ->
            val page = r.openPage(0); val out = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); page.close()
            ok("Android opens the PDF", r.pageCount == 2 && Color.green(out.getPixel(out.width / 2, 20)) > 240)
        } }
    }

    private fun find(n: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.text?.toString() == text || n.contentDescription?.toString() == text) return n
        for (i in 0 until n.childCount) find(n.getChild(i), text)?.let { return it }
        return null
    }

    private fun wait(what: String, ms: Long = 15_000, f: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (f()) return true; Thread.sleep(150) }
        ok(what, false, "timed out"); return false
    }

    private fun press(text: String): Boolean {
        val ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        return wait("press $text") {
            var n = find(ui.rootInActiveWindow, text)
            while (n != null && !(n.isClickable && n.isEnabled)) n = n.parent
            n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    private fun open(kind: String): CaptureJob {
        app.shared.value = null
        val job = CaptureJob(kind)
        app.capture.value = job
        targetContext.startActivity(Intent(targetContext, MainActivity::class.java).putExtra("open", "capture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return job
    }

    private fun photo() {
        val job = open("photo")
        if (!press("Take the picture") || !wait("a photo is taken") { job.shot != null }) return
        ok("a photo is taken", true, "${job.shot!!.length()} bytes")
        if (press("Use") && wait("photo is ready to send") { app.shared.value != null }) ok("photo is ready to send", app.shared.value!!.sources.single().name.endsWith(".jpg"))
    }

    private fun scan() {
        val job = open("scan")
        for (page in 1..2) {
            if (!press("Take the picture") || !wait("page $page is taken") { job.shot != null }) return
            if (!press("Next")) return
            if (page == 1) { if (!press("Add page") || !wait("page 1 is kept") { job.pages.size == 1 && job.shot == null }) return }
        }
        if (press("Use") && wait("scan is ready to send") { app.shared.value != null }) ok("scan is ready to send", app.shared.value!!.sources.single().let { it.name.endsWith(".pdf") && it.size > 1000 }, "${job.pages.size} pages")
    }
}
