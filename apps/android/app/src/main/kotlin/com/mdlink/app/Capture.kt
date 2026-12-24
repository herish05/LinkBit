package com.mdlink.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.mdlink.core.PageFinder
import com.mdlink.core.Pdf
import com.mdlink.core.Pictures
import com.mdlink.core.Source
import com.mdlink.core.Wire
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Date
import java.util.Locale

/** A photo or scan being made. It lives outside the screen, so turning the phone loses nothing. */
class CaptureJob(val kind: String, /** The computer that asked, and its request; null when started here. */ val peer: String? = null, val req: Long = 0) {
    val scan get() = kind == "scan"
    /** The photo just taken, before it was accepted. */
    var shot by mutableStateOf<File?>(null)
    /** Finished pages of a scan, as JPEG files. */
    val pages = mutableStateListOf<File>()
    @Volatile var answered = false
}

private fun uriOf(c: Context, f: File): Uri = FileProvider.getUriForFile(c, "${c.packageName}.files", f)

object Captures {
    private fun dir(c: Context) = File(c.filesDir, "captures").apply { mkdirs() }

    /** Kept for two weeks, because the computer may be away and fetch them later. */
    fun fresh(c: Context, ext: String): File {
        val d = dir(c)
        d.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 14 * 86_400_000L) it.delete() }
        return File.createTempFile("capture", ".$ext", d)
    }

    private fun named(c: Context, f: File, name: String) = Source(uriOf(c, f).toString(), name, f.length())
    private fun stamp() = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())

    fun photo(c: Context, f: File) = named(c, f, "Photo ${stamp()}.jpg")

    fun screen(c: Context, f: File) = named(c, f, "Phone screen ${stamp()}.jpg")

    fun pdf(c: Context, pages: List<File>): Source {
        val f = fresh(c, "pdf")
        f.writeBytes(Pdf.of(pages.map { p ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p.path, o)
            Pdf.Page(p.readBytes(), o.outWidth, o.outHeight)
        }))
        return named(c, f, "Scan ${stamp()}.pdf")
    }

    /** Opens a photo upright, with its long side at most `max`. */
    fun load(f: File, max: Int): Bitmap = decode(ImageDecoder.createSource(f), max)

    internal fun decode(s: ImageDecoder.Source, max: Int): Bitmap = ImageDecoder.decodeBitmap(s) { d, info, _ ->
        val k = max.toFloat() / maxOf(info.size.width, info.size.height)
        if (k < 1) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    /** Corners of the page as fractions, or a frame a little inside the photo. */
    fun corners(photo: Bitmap): FloatArray {
        val w = 200; val h = (200f * photo.height / photo.width).toInt().coerceIn(50, 800)
        val small = Bitmap.createScaledBitmap(photo, w, h, true)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        return PageFinder.find(IntArray(px.size) { luma(px[it]) }, w, h) ?: floatArrayOf(.06f, .06f, .94f, .06f, .94f, .94f, .06f, .94f)
    }

    private fun luma(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10

    /** Cuts the page out, straightens it and, unless `color`, evens out shadows so the paper is white. */
    fun page(photo: Bitmap, corners: FloatArray, color: Boolean): Bitmap {
        val from = FloatArray(8) { if (it % 2 == 0) corners[it] * photo.width else corners[it] * photo.height }
        val (w, h) = PageFinder.size(from)
        val m = Matrix().apply { setPolyToPoly(from, 0, floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat()), 0, 4) }
        val flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(-1); drawBitmap(photo, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
        if (!color) whiten(flat)
        return flat
    }

    /** Divides by the brightness of the paper around each point. */
    private fun whiten(b: Bitmap) {
        val sw = (b.width / 24).coerceAtLeast(4); val sh = (b.height / 24).coerceAtLeast(4)
        val small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(b, sw * 4, sh * 4, true), sw, sh, true)
        val p = IntArray(sw * sh).also { small.getPixels(it, 0, sw, 0, 0, sw, sh) }
        // The brightest neighbour is paper, even where there is writing.
        val paper = IntArray(p.size) { i ->
            val x = i % sw; val y = i / sw
            var r = 1; var g = 1; var u = 1
            for (yy in maxOf(0, y - 2)..minOf(sh - 1, y + 2)) for (xx in maxOf(0, x - 2)..minOf(sw - 1, x + 2)) p[yy * sw + xx].let { c ->
                r = maxOf(r, c shr 16 and 255); g = maxOf(g, c shr 8 and 255); u = maxOf(u, c and 255)
            }
            (255 shl 24) or (r shl 16) or (g shl 8) or u
        }
        val bg = Bitmap.createScaledBitmap(Bitmap.createBitmap(paper, sw, sh, Bitmap.Config.ARGB_8888), b.width, b.height, true)
        val row = IntArray(b.width); val light = IntArray(b.width)
        // A little contrast: 95 % of the paper's brightness already counts as white.
        fun lift(v: Int, max: Int) = (((v * 255f / max.coerceAtLeast(40)) - 30f) * 255f / 212f).toInt().coerceIn(0, 255)
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1); bg.getPixels(light, 0, b.width, 0, y, b.width, 1)
            for (x in row.indices) { val c = row[x]; val l = light[x]
                row[x] = (255 shl 24) or (lift(c shr 16 and 255, l shr 16 and 255) shl 16) or (lift(c shr 8 and 255, l shr 8 and 255) shl 8) or lift(c and 255, l and 255) }
            b.setPixels(row, 0, b.width, 0, y, b.width, 1)
        }
    }

    fun save(b: Bitmap, f: File) = f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 86, it) }
}

/** Pictures between the two clipboards. */
object ClipPictures {
    /** Puts a picture from the computer on this phone's clipboard. */
    fun put(c: Context, data: ByteArray, mime: String): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        if (o.outWidth <= 0 || o.outMimeType != mime) return false
        val dir = File(c.cacheDir, "clip").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // A new name each time, or apps show the picture they remember.
        val f = File(dir, "picture-${System.currentTimeMillis()}.${if (mime == "image/png") "png" else "jpg"}").apply { writeBytes(data) }
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(c.contentResolver, "From computer", uriOf(c, f)))
        return true
    }

    /** The copied picture as a file that fits in a message, or null. Needs the focus, like all clipboard reading. */
    fun get(c: Context): ByteArray? {
        val clip = c.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 } ?: return null
        val uri = clip.getItemAt(0).uri ?: return null
        val cr = c.contentResolver
        if (cr.getType(uri)?.startsWith("image/") != true) return null
        return runCatching {
            val size = cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
            if (size in 1..Wire.MAX_PICTURE) cr.openInputStream(uri)?.use { it.readBytes() }?.takeIf { it.size <= Wire.MAX_PICTURE && Pictures.type(it) != null }?.let { return it }
            // Too large, or a kind the computer does not read: make a JPEG that fits.
            var max = 3000
            while (max > 500) {
                val out = ByteArrayOutputStream()
                Captures.decode(ImageDecoder.createSource(cr, uri), max).compress(Bitmap.CompressFormat.JPEG, 88, out)
                if (out.size() <= Wire.MAX_PICTURE) return out.toByteArray()
                max = max * 2 / 3
            }
            null
        }.getOrNull()
    }
}
