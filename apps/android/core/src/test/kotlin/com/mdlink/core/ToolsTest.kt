package com.mdlink.core

import java.awt.Color
import java.awt.Font
import java.awt.Polygon
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.*

class ToolsTest {
    @Test fun typingIsSentAsAChange() {
        assertEquals(0 to "lo", Typing.change("hel", "hello"))
        assertEquals(1 to "", Typing.change("hello", "hell"))
        assertEquals(3 to "the", Typing.change("teh", "the").let { (n, s) -> n + 1 to "t$s" }) // "t" stays
        assertEquals(1 to "😁", Typing.change("a😀", "a😁"))
        assertEquals(0 to "", Typing.change("same", "same"))
    }

    private fun look(w: Int, h: Int, draw: (java.awt.Graphics2D) -> Unit): IntArray {
        val b = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        b.createGraphics().apply { draw(this); dispose() }
        val noise = kotlin.random.Random(4)
        return IntArray(w * h) { i -> (Color(b.getRGB(i % w, i / w)).run { (red * 3 + green * 6 + blue) / 10 } + noise.nextInt(-6, 7)).coerceIn(0, 255) }
    }

    @Test fun findsATiltedPage() {
        val xs = intArrayOf(40, 160, 175, 25); val ys = intArrayOf(50, 42, 225, 215)
        val got = PageFinder.find(look(200, 266) { g ->
            g.color = Color(95, 70, 50); g.fillRect(0, 0, 200, 266)
            g.color = Color(225, 222, 210); g.fillPolygon(Polygon(xs, ys, 4))
            g.color = Color(40, 40, 60); g.font = Font("Dialog", Font.PLAIN, 11)
            for (y in 75..200 step 14) g.drawString("Notes from class", 48, y)
        }, 200, 266)!!
        for (i in 0..3) {
            assertTrue(abs(got[i * 2] * 200 - xs[i]) < 4, "x$i ${got[i * 2] * 200}")
            assertTrue(abs(got[i * 2 + 1] * 266 - ys[i]) < 4, "y$i ${got[i * 2 + 1] * 266}")
        }
    }

    @Test fun admitsWhenThereIsNoPage() {
        assertNull(PageFinder.find(look(200, 266) { g -> g.color = Color.GRAY; g.fillRect(0, 0, 200, 266) }, 200, 266))
        assertNull(PageFinder.find(look(200, 266) { g -> g.color = Color.WHITE; for (i in 0..5) g.fillOval(i * 33, i * 40, 25, 25) }, 200, 266))
        assertNull(PageFinder.find(look(200, 266) { g -> g.color = Color.WHITE; g.fillRect(90, 0, 14, 266); g.fillRect(0, 120, 200, 30) }, 200, 266)) // a cross
    }

    @Test fun pdfOpensInARealReader() {
        val b = BufferedImage(600, 800, BufferedImage.TYPE_INT_RGB)
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(b, "jpg", it) }.toByteArray()
        val f = File.createTempFile("scan", ".pdf").apply { writeBytes(Pdf.of(listOf(Pdf.Page(jpeg, 600, 800), Pdf.Page(jpeg, 600, 800)))); deleteOnExit() }
        val p = try { ProcessBuilder("pdfinfo", f.path).redirectErrorStream(true).start() } catch (_: java.io.IOException) { return println("pdfinfo is not installed; PDF only checked for its shape") }
        val said = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), said)
        assertTrue(Regex("Pages:\\s+2").containsMatchIn(said) && "Error" !in said && "632 x 842" in said, said)
    }
}
