package com.mdlink.app.hand

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withClip
import com.mdlink.app.App
import com.mdlink.app.R
import com.mdlink.app.screen.InputService

/**
 * What the hand does, shown over whatever is on screen. It never takes a touch. Shown through the
 * accessibility service, or as a plain toast without it.
 */
object HandMessage {
    private val main = Handler(Looper.getMainLooper())
    private var view: Board? = null
    /** Out of the way of a screen picture. */
    private var aside = false

    fun show(title: String, text: String, open: Boolean, ms: Long, counts: Boolean = false) {
        main.post { aside = false; board { say(title, text, open, ms, counts) } ?: android.widget.Toast.makeText(App.self, "$title. $text", android.widget.Toast.LENGTH_LONG).show() }
    }

    /** Follows the real hand: [curl] goes from 0, open, to 1, closed. */
    fun follow(curl: Float, near: Boolean) { main.post { if (!aside) board { follow(curl, near) } } }

    /** Leaves the screen for a moment, so that a picture of it is clean. */
    fun aside(then: () -> Unit) {
        main.post {
            val v = view ?: return@post then()
            aside = true; v.visibility = View.INVISIBLE
            main.postDelayed(then, 80)
        }
    }

    /** The grabbed screen shrinks into the hand and stays there until it is dropped. */
    fun lift(b: Bitmap, ms: Long) { main.post { aside = false; board { lift(b, ms) } } }
    /** What was carried flies off to the other device. */
    fun gave(name: String) { main.post { board { gave(name) } } }
    /** What was dropped here opens out over the screen, and then [then] opens it. */
    fun land(b: Bitmap?, name: String, then: () -> Unit) { main.post { board { land(b, name, then) } ?: then() } }
    fun hide() { main.post { view?.leave() } }

    private fun board(f: Board.() -> Unit): Unit? {
        view?.takeIf { it.isAttachedToWindow }?.let { it.visibility = View.VISIBLE; return it.f() }
        val s = InputService.active ?: return null
        val wm = s.getSystemService(WindowManager::class.java)
        val b = Board(s) { v -> runCatching { wm.removeViewImmediate(v) }; if (view === v) view = null }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "LinkBit hand"; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        if (runCatching { wm.addView(b, p) }.isFailure) return null
        view = b
        return b.f()
    }

    private fun tap(c: Context, strong: Boolean) = runCatching {
        c.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createPredefined(if (strong) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_TICK))
    }

    private class Board(c: Context, private val gone: (Board) -> Unit) : View(c) {
        private val dp = resources.displayMetrics.density
        private val face: Typeface? = ResourcesCompat.getFont(c, R.font.onest)
        private val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF6F4F0.toInt(); textSize = 16.5f * dp; typeface = Typeface.create(face, 600, false) }
        private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFA9A6A2.toInt(); textSize = 13.5f * dp; typeface = face }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val hand = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private var title = ""; private var text = ""
        private var closed = 1f; private var to = 1f
        private var shown = 0f; private var aim = 1f
        /** Whether this is only the hint before a grab, which gives way to every other message. */
        private var hint = false
        /** Light along the edges of the screen. */
        private var glow = 0f; private var glowTo = 0f
        private var picture: Bitmap? = null
        /** 0: as large as the screen. 1: in the hand. 2: gone to the other device. */
        private var way = 1f
        private var mover: ValueAnimator? = null
        private var from = 0L; private var until = 0L
        private var at = SystemClock.uptimeMillis()
        private val end = Runnable { leave() }

        fun say(t: String, s: String, open: Boolean, ms: Long, counts: Boolean = false) {
            hint = false; picture = null; text(t, s); to = if (open) 0f else 1f; glowTo = 0f
            stay(ms, counts)
        }
        private fun text(t: String, s: String) { if (t != title) announceForAccessibility("$t. $s"); title = t; text = s }
        private fun stay(ms: Long, counts: Boolean) {
            aim = 1f; from = SystemClock.uptimeMillis(); until = if (counts) from + ms else 0
            removeCallbacks(end); postDelayed(end, ms); next()
        }

        fun follow(curl: Float, near: Boolean) {
            val idle = aim == 0f || shown == 0f && title.isEmpty()
            if (!hint && !idle) {
                // Something waits to be dropped here: its hand moves like the real one.
                if (until > 0 && picture == null) { to = curl; next() }
                return
            }
            if (!hint) { tap(context, false); picture = null; closed = 0f }
            hint = true; to = curl; glowTo = .45f + .55f * curl
            if (near) text("A little too close", "Move your hand back from the phone.") else text("I see your hand", "Close it to pick up this screen.")
            stay(700, false)
        }

        fun lift(b: Bitmap, ms: Long) {
            tap(context, true)
            say("It is in your hand", "Open your hand at your computer.", false, ms, true)
            picture = b; glow = 1f
            move(0f, 1f, 700) {}
        }
        fun gave(name: String) {
            tap(context, false)
            val b = picture
            say("Dropped on $name", "It is on its way.", true, 2200)
            picture = b; if (b != null) move(1f, 2f, 520) { picture = null }
        }
        fun land(b: Bitmap?, name: String, then: () -> Unit) {
            tap(context, true)
            say("It is here", name, true, 1800)
            if (b == null) return then()
            picture = b; glow = 1f
            move(1f, 0f, 560) { then(); postDelayed({ picture = null; next() }, 350) }
        }
        private fun move(a: Float, b: Float, ms: Long, then: () -> Unit) {
            mover?.run { removeAllListeners(); cancel() }
            way = a
            mover = ValueAnimator.ofFloat(a, b).apply {
                duration = ms; interpolator = DecelerateInterpolator(1.7f)
                addUpdateListener { way = it.animatedValue as Float; invalidate() }
                addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(x: Animator) = then() })
                start()
            }
        }
        fun leave() { aim = 0f; glowTo = 0f; removeCallbacks(end); next() }
        private fun next() { invalidate() }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.uptimeMillis(); val k = ((now - at) / 90f).coerceIn(.08f, 1f); at = now
            shown += (aim - shown) * k; closed += (to - closed) * k; glow += (glowTo - glow) * k * .5f
            if (aim == 0f && shown < .02f) { post { gone(this) }; return }
            if (abs(aim - shown) > .005f || abs(to - closed) > .005f || abs(glow - glowTo) > .005f || until > 0) postInvalidateOnAnimation()
            if (glow > .01f) edges(c)
            val w = minOf(width - 32 * dp, 380 * dp); val h = 84 * dp
            val x = (width - w) / 2; val y = 54 * dp - (1 - shown) * 150 * dp
            val seat = RectF(x + 12 * dp, y + 12 * dp, x + 72 * dp, y + 72 * dp)
            if (way < 1f) picture(c, seat)
            val box = RectF(x, y, x + w, y + h)
            fill.alpha = 255; fill.shader = null; fill.color = 0xFF1B1B1E.toInt(); c.drawRoundRect(box, 28 * dp, 28 * dp, fill)
            fill.style = Paint.Style.STROKE; fill.strokeWidth = dp; fill.color = 0xFF36363D.toInt(); c.drawRoundRect(box, 28 * dp, 28 * dp, fill)
            if (hint) {
                // The edge fills while the hand closes, so it is clear that the hand is followed.
                val ring = Path().apply { addRoundRect(box, 28 * dp, 28 * dp, Path.Direction.CW) }
                val m = PathMeasure(ring, false); val part = Path()
                m.getSegment(0f, m.length * closed.coerceAtLeast(.04f), part, true)
                fill.strokeWidth = 3 * dp; fill.strokeCap = Paint.Cap.ROUND; fill.color = mix(COOL, WARM, (closed - .5f) * 6); c.drawPath(part, fill); fill.strokeCap = Paint.Cap.BUTT
            }
            fill.style = Paint.Style.FILL
            fill.shader = LinearGradient(seat.left, seat.bottom, seat.right, seat.top, 0xFF15405F.toInt(), 0xFF7A3012.toInt(), Shader.TileMode.CLAMP); fill.color = Color.BLACK
            c.drawRoundRect(seat, 18 * dp, 18 * dp, fill); fill.shader = null
            if (way >= 1f) picture(c, seat)
            c.save(); c.translate(seat.left + 5 * dp, seat.top + (if (picture != null) 12 else 4) * dp); c.scale(.5f * dp, .5f * dp)
            HandShape.draw(c, hand, HandShape.mix(closed), 1f, if (hint) mix(0xFFF6F4F0.toInt(), WARM, closed) else WARM, 0xFF332A2C.toInt())
            c.restore()
            val room = w - 98 * dp
            c.drawText(TextUtils.ellipsize(title, head, room, TextUtils.TruncateAt.END).toString(), x + 86 * dp, y + 38 * dp, head)
            c.drawText(TextUtils.ellipsize(text, body, room, TextUtils.TruncateAt.END).toString(), x + 86 * dp, y + 60 * dp, body)
            if (until > now) {
                val left = (until - now).toFloat() / (until - from)
                fill.color = WARM; c.drawRoundRect(RectF(x + 28 * dp, y + h - 8 * dp, x + 28 * dp + (w - 56 * dp) * left, y + h - 5 * dp), 2 * dp, 2 * dp, fill)
            }
        }

        /** Between the whole screen, the hand, and the way out at the top. */
        private fun picture(c: Canvas, seat: RectF) {
            val b = picture ?: return
            val t = way.coerceAtMost(1f); val out = (way - 1).coerceAtLeast(0f)
            val small = 88 * dp / maxOf(b.width, b.height)
            val full = minOf(width / b.width.toFloat(), height / b.height.toFloat())
            val s = (full + (small - full) * t) * (1 - .4f * out)
            val cx = width / 2f + (seat.centerX() - width / 2f) * t; val cy = height / 2f + (seat.centerY() - 16 * dp - height / 2f) * t - out * 220 * dp
            c.save(); c.translate(cx, cy); c.rotate(-7f * t + 14f * out)
            val r = RectF(-b.width * s / 2, -b.height * s / 2, b.width * s / 2, b.height * s / 2)
            val round = (30 - 22 * t) * dp
            fill.shader = null; fill.alpha = (255 * (1 - out)).toInt()
            c.withClip(Path().apply { addRoundRect(r, round, round, Path.Direction.CW) }) { drawBitmap(b, null, r, fill) }
            fill.style = Paint.Style.STROKE; fill.strokeWidth = 1.6f * dp; fill.color = Color.WHITE; fill.alpha = (210 * (1 - out)).toInt()
            c.drawRoundRect(r, round, round, fill)
            fill.style = Paint.Style.FILL; fill.alpha = 255
            c.restore()
        }

        private fun edges(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val d = (16 + 26 * glow) * dp
            val a = mix(COOL, WARM, (closed - .5f) * 6) and 0xFFFFFF or ((170 * glow).toInt().coerceIn(0, 255) shl 24); val none = a and 0xFFFFFF
            fun side(x0: Float, y0: Float, x1: Float, y1: Float, r: RectF) { fill.color = Color.BLACK; fill.shader = LinearGradient(x0, y0, x1, y1, a, none, Shader.TileMode.CLAMP); c.drawRect(r, fill) }
            side(0f, 0f, d, 0f, RectF(0f, 0f, d, h)); side(w, 0f, w - d, 0f, RectF(w - d, 0f, w, h))
            side(0f, 0f, 0f, d, RectF(0f, 0f, w, d)); side(0f, h, 0f, h - d, RectF(0f, h - d, w, h))
            fill.shader = null
        }
        private fun mix(a: Int, b: Int, k: Float) = androidx.core.graphics.ColorUtils.blendARGB(a, b, k.coerceIn(0f, 1f))
        private fun abs(v: Float) = kotlin.math.abs(v)
    }
    private const val WARM = 0xFFFF7A33.toInt()
    private const val COOL = 0xFF5BB8F5.toInt()
}

/** A hand drawn from its 21 points. The two poses are real hands, in a square of 100. */
object HandShape {
    private val OPEN = floatArrayOf(50f, 92f, 63f, 84f, 70f, 71f, 75f, 59f, 80f, 50f, 59f, 58f, 61f, 40f, 61f, 30f, 60f, 23f, 50f, 58f, 49f, 39f, 47f, 28f, 45f, 19f, 42f, 60f, 38f, 43f, 36f, 33f, 33f, 26f, 35f, 64f, 30f, 52f, 28f, 44f, 25f, 39f)
    private val FIST = floatArrayOf(50f, 92f, 63f, 87f, 73f, 72f, 70f, 59f, 57f, 55f, 60f, 56f, 64f, 49f, 64f, 62f, 62f, 67f, 50f, 58f, 54f, 49f, 55f, 67f, 51f, 69f, 41f, 60f, 45f, 52f, 47f, 69f, 43f, 72f, 30f, 64f, 35f, 59f, 39f, 69f, 36f, 72f)
    fun mix(k: Float) = FloatArray(42) { OPEN[it] + (FIST[it] - OPEN[it]) * k }

    private fun line(at: FloatArray, vararg i: Int) = Path().apply { i.forEachIndexed { n, p -> if (n == 0) moveTo(at[p * 2], at[p * 2 + 1]) else lineTo(at[p * 2], at[p * 2 + 1]) } }

    /** [gap] is the colour behind the hand, which keeps the fingers apart. */
    fun draw(c: Canvas, p: Paint, at: FloatArray, k: Float, fill: Int, gap: Int) {
        p.color = fill; p.style = Paint.Style.FILL_AND_STROKE; p.strokeWidth = 9 * k
        // The wrist is one point; a real one is about half as wide as the palm.
        val wx = .24f * (at[10] - at[34]); val wy = .24f * (at[11] - at[35])
        c.drawPath(line(at, 1, 5, 9, 13, 17).apply { lineTo(at[0] - wx, at[1] - wy); lineTo(at[0] + wx, at[1] + wy); close() }, p)
        p.style = Paint.Style.STROKE
        for (b in intArrayOf(17, 13, 9, 5, 1)) {
            val f = line(at, b, b + 1, b + 2, b + 3)
            p.color = gap; p.strokeWidth = 11.5f * k; c.drawPath(f, p)
            p.color = fill; p.strokeWidth = 8.5f * k; c.drawPath(f, p)
        }
    }
}
