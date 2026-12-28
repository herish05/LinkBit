package com.mdlink.core

import kotlin.math.abs
import kotlin.math.hypot

enum class Pose { OPEN, FIST, TWO, OTHER }
/** GRAB: an open hand closed. DROP: a closed hand opened while another device holds something. LEFT and RIGHT are the person's own. */
enum class Gesture { GRAB, DROP, TWO, LEFT, RIGHT }

/** A hand in one picture. Lengths are fractions of the picture's width. */
data class SeenHand(val pose: Pose, val x: Float, val y: Float, val size: Float)

/** From hands to gestures. Twin of native/hand/src/gesture.rs; both must pass packages/protocol/gestures.json. */
class Gestures {
    companion object {
        private const val NEAR = 0.06f
        private const val LOST = 800L
        private const val REST = 120L
        private const val TURN = 1000L
        /** An open hand held still for this long drops as well: on the way over it is rarely seen closed. */
        private const val OFFER = 350L
        /** A pose that comes back after this long was never left: the pictures between were misread. */
        private const val BLINK = 170L

        /** A hand nearer than this no longer fits in the picture. */
        const val CLOSE = 0.42f

        /**
         * [reach] is how far the tip of each finger is from the wrist, compared with its middle joint.
         * One finger of an open or closed hand may be misread, because one is often hidden behind another.
         */
        fun pose(reach: FloatArray): Pose {
            val long = reach.count { it > 1.1f }; val short = reach.count { it < .95f }
            return when {
                long >= 3 -> Pose.OPEN
                long == 0 && short >= 3 -> Pose.FIST
                // Half hidden fingers read as neither; together they still tell a closed hand.
                long == 0 && short == 2 && reach.sum() < 3.7f -> Pose.FIST
                long == 2 && short == 2 && reach[0] > 1.1f && reach[1] > 1.1f -> Pose.TWO
                else -> Pose.OTHER
            }
        }

        /** From 0, open, to 1, closed. For showing the movement, not for deciding. */
        fun curl(reach: FloatArray) = ((1.25f - reach.average().toFloat()) / .5f).coerceIn(0f, 1f)

        /** [at] holds x and y of 21 points: the wrist, then four for each finger from the thumb on. */
        fun seen(at: FloatArray, reach: FloatArray, width: Int) = SeenHand(
            pose(reach), (at[0] + at[10] + at[34]) / 3 / width, (at[1] + at[11] + at[35]) / 3 / width, hypot(at[0] - at[18], at[1] - at[19]) / width,
        )
    }

    private var pose: Pose? = null
    private var since = 0L
    private var count = 0
    /** The pose before this one: since when, how many pictures, and when it was last seen. */
    private class Past(val pose: Pose, val since: Long, val count: Int, val last: Long)
    private var past: Past? = null
    private var first = 0L
    private var last: Long? = null
    private var open: Long? = null
    private var fist: Long? = null
    private var quiet = 0L
    private var told = false
    private val path = ArrayDeque<Triple<Long, Float, Float>>()

    private fun forget() { pose = null; past = null; since = 0; count = 0; last = null; open = null; fist = null; told = false; path.clear() }

    /** [t] in milliseconds. [holding]: another device has something to drop here. [more]: waves and two fingers count. */
    fun step(t: Long, seen: SeenHand?, holding: Boolean, more: Boolean): Gesture? {
        val s = seen?.takeIf { it.size >= NEAR } ?: run { if (last?.let { t - it > LOST } == true) forget(); return null }
        val before = last
        if (before == null) first = t
        last = t
        if (pose != s.pose) {
            val old = pose?.let { Past(it, since, count, before ?: t) }
            val p = past
            if (p != null && p.pose == s.pose && t - p.last <= BLINK) { since = p.since; count = p.count } else { since = t; count = 0; told = false }
            pose = s.pose; past = old
        }
        count++
        if (s.pose == Pose.FIST || s.pose == Pose.TWO) path.clear() else path.addLast(Triple(t, s.x, s.y))
        while (path.isNotEmpty() && t - path.first().first > 600) path.removeFirst()
        // One picture can be misread; two in a row rarely are.
        if (count < 2 || t < quiet) return null
        fun within(a: Long?) = a != null && t - a <= TURN
        val g = when (s.pose) {
            Pose.OPEN -> {
                val still = path.all { t - it.first > 250 || hypot(it.second - s.x, it.third - s.y) < 0.6f * s.size }
                if (t - since >= REST && still) open = t
                if (holding && (within(fist) || still && t - since >= OFFER)) Gesture.DROP else if (more) wave(s) else null
            }
            Pose.FIST -> {
                if (t - since >= 100) fist = t
                if (!holding && within(open)) Gesture.GRAB else null
            }
            Pose.TWO -> if (more && !told && t - since >= 700) { told = true; Gesture.TWO } else null
            Pose.OTHER -> null
        } ?: return null
        open = null; fist = null; past = null; path.clear()
        quiet = t + if (g == Gesture.TWO) 300 else 1000
        return g
    }

    /** Whether closing the hand now would grab. */
    fun ready(t: Long) = t >= quiet && open?.let { t - it <= TURN } == true

    private fun wave(s: SeenHand): Gesture? {
        // A hand that only comes into the picture is not a wave.
        val (_, x, y) = path.firstOrNull { it.first - first >= 250 } ?: return null
        val dx = s.x - x; val dy = s.y - y
        if (abs(dx) <= maxOf(1.5f * s.size, 0.22f) || abs(dy) >= abs(dx) / 2) return null
        // The picture is not mirrored, so the person's left is its right.
        return if (dx > 0) Gesture.LEFT else Gesture.RIGHT
    }
}
