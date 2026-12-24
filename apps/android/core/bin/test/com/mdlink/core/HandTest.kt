package com.mdlink.core

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

class HandTest {
    @Test fun sharedGestures() {
        val v = Wire.json.parseToJsonElement(File(System.getProperty("repo"), "packages/protocol/gestures.json").readText()).jsonObject
        for (s in v["scenarios"]!!.jsonArray.map { it.jsonObject }) {
            fun on(k: String) = s[k]?.jsonPrimitive?.boolean == true
            val m = Gestures()
            val got = s["steps"]!!.jsonArray.mapNotNull { e ->
                val (t, p, x) = e.jsonArray
                val pose = when (p.jsonPrimitive.contentOrNull) { null -> null; "open" -> Pose.OPEN; "fist" -> Pose.FIST; "two" -> Pose.TWO; else -> Pose.OTHER }
                m.step(t.jsonPrimitive.long, pose?.let { SeenHand(it, x.jsonPrimitive.float, .4f, s["size"]?.jsonPrimitive?.float ?: .15f) }, on("holding"), on("more"))
                    ?.let { listOf(t.jsonPrimitive.long.toString(), it.name.lowercase()) }
            }
            assertEquals(s["want"]!!.jsonArray.map { w -> w.jsonArray.map { it.jsonPrimitive.content } }, got, s["name"].toString())
        }
    }

    @Test fun oneHiddenFingerDoesNotMatter() {
        fun p(vararg r: Float) = Gestures.pose(r)
        assertEquals(Pose.FIST, p(1f, .6f, .6f, .7f)); assertEquals(Pose.OPEN, p(1.05f, 1.3f, 1.3f, 1.3f)); assertEquals(Pose.OTHER, p(1.35f, .6f, .6f, .7f))
        assertEquals(Pose.OTHER, p(1.3f, 1.3f, 1f, 1f)); assertEquals(Pose.TWO, p(1.3f, 1.3f, .7f, .7f))
    }
}
