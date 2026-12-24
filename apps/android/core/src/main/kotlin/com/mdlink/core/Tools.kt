package com.mdlink.core

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot

/** Clipboard pictures. Twin of `picture` in native/core/src/node.rs. */
object Pictures {
    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private fun ByteArray.starts(p: ByteArray) = size >= p.size && p.indices.all { this[it] == p[it] }

    fun type(b: ByteArray): String? = if (b.starts(PNG)) "image/png" else if (b.starts(JPEG)) "image/jpeg" else null
    fun decode(s: String): ByteArray? = runCatching { java.util.Base64.getDecoder().decode(s) }.getOrNull()?.takeIf { it.size <= Wire.MAX_PICTURE && type(it) != null }
}

/** Keyboards replace whole words, so typing is sent as the difference between two texts. */
object Typing {
    /** How many characters to delete at the end, and what to type after that. */
    fun change(old: String, new: String): Pair<Int, String> {
        var n = old.commonPrefixWith(new).length
        // Never cut an emoji in half.
        if (n > 0 && old[n - 1].isHighSurrogate()) n--
        return old.codePointCount(n, old.length) to new.substring(n)
    }
}

/** Finds a sheet of paper in a photo: the largest bright area, if it has four sides. */
object PageFinder {
    /**
     * [luma] holds brightness 0..255 of a small picture, about 200 pixels wide.
     * Returns x and y of the corners as fractions: top left, top right, bottom right, bottom left.
     */
    fun find(luma: IntArray, w: Int, h: Int): FloatArray? {
        val cut = threshold(luma)
        val on = BooleanArray(luma.size) { luma[it] > cut }
        var best = IntArray(0)
        val seen = BooleanArray(luma.size)
        val queue = IntArray(luma.size)
        for (s in luma.indices) {
            if (!on[s] || seen[s]) continue
            var head = 0; var tail = 0
            queue[tail++] = s; seen[s] = true
            while (head < tail) {
                val p = queue[head++]; val x = p % w
                fun visit(q: Int, ok: Boolean) { if (ok && on[q] && !seen[q]) { seen[q] = true; queue[tail++] = q } }
                visit(p - 1, x > 0); visit(p + 1, x < w - 1); visit(p - w, p >= w); visit(p + w, p < luma.size - w)
            }
            if (tail > best.size) best = queue.copyOf(tail)
        }
        if (best.size < luma.size * 0.12) return null
        fun far(f: (Int, Int) -> Int) = best.maxBy { f(it % w, it / w) }
        val c = intArrayOf(far { x, y -> -x - y }, far { x, y -> x - y }, far { x, y -> x + y }, far { x, y -> y - x })
        val xs = c.map { it % w }; val ys = c.map { it / w }
        val area = abs((0..3).sumOf { i -> val j = (i + 1) % 4; xs[i] * ys[j] - xs[j] * ys[i] }) / 2.0
        // Writing leaves holes, so the area may hold less than its outline, but hardly more. A page that fills the photo needs no cutting.
        if (area < luma.size * 0.12 || area > luma.size * 0.97 || best.size / area !in 0.7..1.12) return null
        return FloatArray(8) { i -> val p = i / 2; if (i % 2 == 0) (xs[p] + .5f) / w else (ys[p] + .5f) / h }
    }

    /** Otsu: the brightness that best separates paper from table. */
    private fun threshold(luma: IntArray): Int {
        val n = IntArray(256); for (v in luma) n[v]++
        val sum = n.indices.sumOf { it.toDouble() * n[it] }
        var below = 0; var part = 0.0; var best = -1.0; var at = 127
        for (t in 0..255) {
            below += n[t]; part += t.toDouble() * n[t]
            val above = luma.size - below
            if (below == 0 || above == 0) continue
            val d = part / below - (sum - part) / above
            val v = below.toDouble() * above * d * d
            if (v > best) { best = v; at = t }
        }
        return at
    }

    /** Width and height of the straightened page, for corners in pixels. */
    fun size(c: FloatArray): Pair<Int, Int> {
        fun len(a: Int, b: Int) = hypot(c[a * 2] - c[b * 2], c[a * 2 + 1] - c[b * 2 + 1])
        return maxOf(len(0, 1), len(3, 2)).toInt().coerceAtLeast(1) to maxOf(len(0, 3), len(1, 2)).toInt().coerceAtLeast(1)
    }
}

/** The smallest PDF that holds one JPEG per page. */
object Pdf {
    class Page(val jpeg: ByteArray, val width: Int, val height: Int)

    fun of(pages: List<Page>): ByteArray {
        val out = ByteArrayOutputStream()
        val at = ArrayList<Int>()
        fun put(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        fun begin() { at += out.size(); put("${at.size} 0 obj\n") }
        put("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n")
        begin(); put("<</Type/Catalog/Pages 2 0 R>>\nendobj\n")
        begin(); put("<</Type/Pages/Count ${pages.size}/Kids[${pages.indices.joinToString(" ") { "${3 + it * 3} 0 R" }}]>>\nendobj\n")
        for ((i, p) in pages.withIndex()) {
            val me = 3 + i * 3
            // The long side is that of A4 paper, 842 points.
            val k = 842.0 / maxOf(p.width, p.height)
            val w = Math.round(p.width * k); val h = Math.round(p.height * k)
            begin(); put("<</Type/Page/Parent 2 0 R/MediaBox[0 0 $w $h]/Resources<</XObject<</I ${me + 1} 0 R>>>>/Contents ${me + 2} 0 R>>\nendobj\n")
            begin(); put("<</Type/XObject/Subtype/Image/Width ${p.width}/Height ${p.height}/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length ${p.jpeg.size}>>\nstream\n")
            out.write(p.jpeg); put("\nendstream\nendobj\n")
            val draw = "q $w 0 0 $h 0 0 cm /I Do Q"
            begin(); put("<</Length ${draw.length}>>\nstream\n$draw\nendstream\nendobj\n")
        }
        val table = out.size()
        put("xref\n0 ${at.size + 1}\n0000000000 65535 f \n")
        for (o in at) put("%010d 00000 n \n".format(java.util.Locale.ROOT, o))
        put("trailer\n<</Size ${at.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return out.toByteArray()
    }
}
