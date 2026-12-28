package com.mdlink.app.hand

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp
import kotlin.math.hypot

/**
 * A camera picture in RGBA. [turn] is the clockwise turn in degrees that makes it upright.
 * It is not turned: the networks read through it.
 */
class Frame(val w: Int, val h: Int, val stride: Int, val turn: Int, rgba: ByteBuffer) {
    /** One copy at once is much quicker than asking the camera's memory for each point. */
    val bytes = ByteArray(stride * h).also { rgba.rewind(); rgba.get(it, 0, minOf(it.size, rgba.remaining())) }
    val upright get() = if (turn % 180 == 0) w to h else h to w
}

/** [at] holds x and y of 21 points in pixels of the upright picture. [reach] is measured in space, see [com.mdlink.core.Gestures.pose]. */
class Found(val at: FloatArray, val reach: FloatArray)

/**
 * Finds a palm, then 21 points on the hand. Twin of native/hand/src/eye.rs with the same
 * networks. Runs on this phone; pictures are neither stored nor sent. Not thread safe.
 */
class Eye(c: Context) : Closeable {
    private class Area(val x: Float, val y: Float, val ux: Float, val uy: Float, val size: Float) {
        fun x(a: Float, b: Float) = x + size * (-uy * a - ux * b)
        fun y(a: Float, b: Float) = y + size * (ux * a - uy * b)
    }

    private class Net(c: Context, name: String, val side: Int) : Closeable {
        val run = Interpreter(
            c.assets.openFd("hand/$name").use { f -> FileInputStream(f.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) } },
            Interpreter.Options().setNumThreads(2),
        )
        private fun buffer(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val input = buffer(side * side * 3)
        val pixels = FloatArray(side * side * 3)
        val outputs = List(run.outputTensorCount) { buffer(run.getOutputTensor(it).numElements()) }
        fun go() {
            input.rewind(); outputs.forEach { it.rewind() }
            run.runForMultipleInputsOutputs(arrayOf(input), outputs.withIndex().associate { it.index to it.value })
        }
        override fun close() = run.close()
    }

    private val palm = Net(c, "palm.tflite", 192)
    private val hand = Net(c, "hand.tflite", 224)
    private var follow: Area? = null
    /** Pictures in a row without a hand where one was. */
    private var missed = 0
    val following get() = follow != null

    override fun close() { palm.close(); hand.close() }

    private companion object { /** How many pictures a lost hand is looked for in its last place. */ const val MISSES = 8 }

    fun look(f: Frame): Found? {
        val old = follow; follow = null
        var at = old?.let { points(f, it) }
        if (at == null) {
            at = find(f)?.let { points(f, it) }
            // A hand that closes fast is blurred, and the first network knows open palms best. So the
            // same place is looked at a few more times.
            if (at == null) { if (old != null && ++missed <= MISSES) follow = old else missed = 0; return null }
        }
        missed = 0
        return Found(FloatArray(42) { i ->
            val x = at[i / 2 * 2]; val y = at[i / 2 * 2 + 1]
            when (f.turn) {
                90 -> if (i % 2 == 0) f.h - y else x
                180 -> if (i % 2 == 0) f.w - x else f.h - y
                270 -> if (i % 2 == 0) y else f.w - x
                else -> at[i]
            }
        }, reach())
    }

    private fun reach(): FloatArray {
        val m = hand.outputs[3]
        fun far(i: Int): Float { var s = 0f; for (k in 0..2) { val d = m[i * 3 + k] - m[k]; s += d * d }; return kotlin.math.sqrt(s) }
        return FloatArray(4) { val t = 8 + it * 4; far(t) / far(t - 2).coerceAtLeast(1e-4f) }
    }

    private fun cut(f: Frame, a: Area, n: Net) {
        val side = n.side; val out = n.pixels; val p = f.bytes; val w = f.w - 1; val h = f.h - 1; val stride = f.stride
        var q = 0
        for (j in 0 until side) for (i in 0 until side) {
            val u = (i + .5f) / side - .5f; val v = (j + .5f) / side - .5f
            val fx = a.x(u, v) - .5f; val fy = a.y(u, v) - .5f
            if (fx < 0 || fy < 0 || fx >= w || fy >= h) { out[q] = 0f; out[q + 1] = 0f; out[q + 2] = 0f; q += 3; continue }
            val x = fx.toInt(); val y = fy.toInt(); val dx = fx - x; val dy = fy - y
            val a00 = (1 - dx) * (1 - dy) / 255f; val a10 = dx * (1 - dy) / 255f; val a01 = (1 - dx) * dy / 255f; val a11 = dx * dy / 255f
            var o = y * stride + x * 4
            for (k in 0..2) {
                out[q++] = (p[o].toInt() and 255) * a00 + (p[o + 4].toInt() and 255) * a10 + (p[o + stride].toInt() and 255) * a01 + (p[o + stride + 4].toInt() and 255) * a11
                o++
            }
        }
        n.input.clear(); n.input.put(out)
    }

    private fun find(f: Frame): Area? {
        val (ux, uy) = when (f.turn) { 90 -> -1f to 0f; 180 -> 0f to 1f; 270 -> 1f to 0f; else -> 0f to -1f }
        val all = Area(f.w / 2f, f.h / 2f, ux, uy, maxOf(f.w, f.h).toFloat())
        cut(f, all, palm); palm.go()
        val (boxes, scores) = palm.outputs.sortedByDescending { it.capacity() }
        var i = 0
        for (k in 1 until scores.capacity()) if (scores[k] > scores[i]) i = k
        if (1 / (1 + exp(-scores[i])) < .5f) return null
        // Centres of the squares the network looks at: 24 by 24 twice, then 12 by 12 six times.
        val side = if (i < 1152) 24 else 12
        val cell = if (i < 1152) i / 2 else (i - 1152) / 6
        val ax = (cell % side + .5f) / side - .5f; val ay = (cell / side + .5f) / side - .5f
        fun v(k: Int) = boxes[i * 18 + k] / palm.side
        fun x(k: Int) = all.x(v(k) + ax, v(k + 1) + ay)
        fun y(k: Int) = all.y(v(k) + ax, v(k + 1) + ay)
        // Points 0 and 2 are the wrist and the base of the middle finger.
        val l = hypot(x(8) - x(4), y(8) - y(4)).coerceAtLeast(1e-3f)
        val vx = (x(8) - x(4)) / l; val vy = (y(8) - y(4)) / l
        val tall = v(3) * all.size
        return Area(x(0) + vx * tall / 2, y(0) + vy * tall / 2, vx, vy, 2.6f * maxOf(tall, v(2) * all.size))
    }

    private fun points(f: Frame, a: Area): FloatArray? {
        if (a.size < 24) return null
        cut(f, a, hand); hand.go()
        // In order: the points, whether it is a hand, left or right, and points in metres.
        if (hand.outputs[1][0] < .6f) return null
        val o = hand.outputs[0]
        val at = FloatArray(42) { val p = it / 2 * 3; val u = o[p] / hand.side - .5f; val v = o[p + 1] / hand.side - .5f; if (it % 2 == 0) a.x(u, v) else a.y(u, v) }
        follow = around(at)
        return at
    }

    /** Where the hand will be in the next picture. */
    private fun around(at: FloatArray): Area {
        val l = hypot(at[18] - at[0], at[19] - at[1]).coerceAtLeast(1e-3f)
        val ux = (at[18] - at[0]) / l; val uy = (at[19] - at[1]) / l
        var x0 = Float.MAX_VALUE; var y0 = x0; var x1 = -x0; var y1 = -x0
        for (i in 0..20) {
            val x = -uy * at[i * 2] + ux * at[i * 2 + 1]; val y = -ux * at[i * 2] - uy * at[i * 2 + 1]
            x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
        }
        val mx = (x0 + x1) / 2; val my = (y0 + y1) / 2
        // Room for a closed hand that opens before the next picture.
        return Area(-uy * mx - ux * my, ux * mx - uy * my, ux, uy, maxOf(maxOf(x1 - x0, y1 - y0) * 1.6f, 1.9f * l))
    }
}
