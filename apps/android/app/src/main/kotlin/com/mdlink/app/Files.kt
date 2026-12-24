package com.mdlink.app

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import android.webkit.MimeTypeMap
import com.mdlink.core.FsEntry
import com.mdlink.core.LinkException
import com.mdlink.core.MediaItem
import com.mdlink.core.Sink
import com.mdlink.core.Source
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** A pending entry in the public Downloads collection: resumable, and hidden from other apps until complete. */
class DownloadSink(private val c: Context, private val uri: Uri) : Sink {
    override val ref = uri.toString()
    private fun fd(mode: String): ParcelFileDescriptor = c.contentResolver.openFileDescriptor(uri, mode) ?: throw FileNotFoundException(ref)
    /** Android reserves the name first and creates the file on the first write, so a new entry has no file yet. */
    override fun length() = try { fd("r").use { it.statSize.coerceAtLeast(0) } } catch (e: FileNotFoundException) { 0L }
    override fun read(): InputStream = ParcelFileDescriptor.AutoCloseInputStream(fd("r"))
    override fun append(offset: Long): OutputStream {
        val s = ParcelFileDescriptor.AutoCloseOutputStream(fd("rw")) as FileOutputStream
        s.channel.truncate(offset)
        s.channel.position(offset)
        return s
    }
    override fun commit(): String {
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return ref
    }
    override fun discard() { runCatching { c.contentResolver.delete(uri, null, null) } }
}

/** All file access goes through MediaStore and folders the user picked. No broad storage permission. */
class Files(private val c: Context, private val folders: () -> Set<String>) {
    private val cr = c.contentResolver
    private val root = "${Environment.DIRECTORY_DOWNLOADS}/${c.getString(R.string.app_name).filter { it.isLetterOrDigit() || it == ' ' }.replace("  ", " ").trim()}"

    // ---- receiving ----

    fun createSink(name: String): Sink {
        val leaf = name.substringAfterLast('/')
        val dir = name.substringBeforeLast('/', "")
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, leaf)
            put(MediaStore.Downloads.MIME_TYPE, mime(leaf))
            put(MediaStore.Downloads.RELATIVE_PATH, if (dir.isEmpty()) root else "$root/$dir")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        // MediaStore adds "(1)" by itself when the name is taken.
        val uri = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
            ?: throw LinkException("PERMISSION_DENIED", "Android refused to create a file in Downloads")
        // Create the file now, so the entry can be found again if the transfer is interrupted before any data.
        cr.openFileDescriptor(uri, "w")?.close() ?: throw LinkException("STORAGE", "Android could not create the file in Downloads")
        return DownloadSink(c, uri)
    }

    /** Deletes our unfinished downloads that no transfer refers to any more. */
    fun dropOrphans(used: Set<String>) {
        val base = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val where = "${MediaStore.MediaColumns.IS_PENDING}=1 AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?"
        val ids = if (Build.VERSION.SDK_INT >= 30) cr.query(base, arrayOf(MediaStore.MediaColumns._ID), android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, where)
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(c.packageName))
        }, null) else @Suppress("DEPRECATION") cr.query(MediaStore.setIncludePending(base), arrayOf(MediaStore.MediaColumns._ID), where, arrayOf(c.packageName), null)
        ids?.use {
            while (it.moveToNext()) ContentUris.withAppendedId(base, it.getLong(0)).let { u -> if (u.toString() !in used) runCatching { cr.delete(u, null, null) } }
        }
    }

    fun reopenSink(ref: String): Sink? {
        val uri = Uri.parse(ref)
        return runCatching { cr.openFileDescriptor(uri, "r")?.use { DownloadSink(c, uri) } }.getOrNull()
    }

    private fun mime(name: String) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    // ---- sending ----

    fun open(ref: String, offset: Long): InputStream {
        val fd = try { cr.openFileDescriptor(Uri.parse(ref), "r") } catch (e: SecurityException) {
            throw LinkException("PERMISSION_DENIED", "Access to this file has expired. Select it again.")
        } ?: throw FileNotFoundException(ref)
        val s: FileInputStream = ParcelFileDescriptor.AutoCloseInputStream(fd)
        if (offset > 0) s.channel.position(offset)
        return s
    }

    /** Turns picker results into sources, keeping access so an interrupted transfer can resume later. */
    fun describe(uris: List<Uri>): List<Source> = uris.mapNotNull { uri ->
        runCatching { cr.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        var name: String? = null
        var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { name = it.getString(0); if (!it.isNull(1)) size = it.getLong(1) }
            }
        }
        // The descriptor knows the true size; some providers misreport it.
        val real = runCatching { cr.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        if (real >= 0) size = real
        if (size < 0) null else Source(uri.toString(), safe(name ?: uri.lastPathSegment ?: "file"), size)
    }

    private fun safe(n: String) = n.replace('/', '_').ifBlank { "file" }

    fun describeTree(tree: Uri): List<Source> {
        runCatching { cr.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val out = ArrayList<Source>()
        walk(tree, id, safe(docName(DocumentsContract.buildDocumentUriUsingTree(tree, id)) ?: "Folder"), out)
        return out
    }

    private class Doc(val id: String, val name: String, val dir: Boolean, val size: Long, val modified: Long)

    private fun docName(uri: Uri) = runCatching {
        cr.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private fun children(tree: Uri, id: String): List<Doc> {
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        return cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use {
            buildList { while (it.moveToNext()) add(Doc(it.getString(0), it.getString(1) ?: "?", it.getString(2) == Document.MIME_TYPE_DIR, it.getLong(3), it.getLong(4))) }
        }.orEmpty()
    }

    private fun walk(tree: Uri, id: String, path: String, out: MutableList<Source>) {
        for (d in children(tree, id)) {
            if (out.size >= 50_000) return
            val p = "$path/${safe(d.name)}"
            if (d.dir) walk(tree, d.id, p, out) else out += Source(DocumentsContract.buildDocumentUriUsingTree(tree, d.id).toString(), p, d.size)
        }
    }

    // ---- browsing from the computer ----
    // Paths are "m:<kind>" for the media collections and "t:<hex tree>:<hex document>" for picked folders.

    private fun hex(s: String) = s.encodeToByteArray().joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray().decodeToString()
    private fun notShared(): Nothing = throw LinkException("NOT_FOUND", "This item is not shared by the phone.")

    /** Only folders in the user's current list are served, whatever the path claims. */
    private fun treeOf(path: String): Pair<Uri, String> {
        val p = path.split(':')
        if (p.size != 3 || p[0] != "t") notShared()
        val tree = runCatching { unhex(p[1]) }.getOrNull()?.takeIf { it in folders() } ?: notShared()
        return Uri.parse(tree) to unhex(p[2])
    }

    fun list(path: String): List<FsEntry> {
        if (path.isEmpty()) {
            val media = KINDS.keys.filter(::canRead).map { FsEntry(it.replaceFirstChar(Char::uppercase) + if (it == "audio") "" else "s", "m:$it", true) }
            val picked = folders().map { t ->
                val uri = Uri.parse(t); val id = DocumentsContract.getTreeDocumentId(uri)
                FsEntry(docName(DocumentsContract.buildDocumentUriUsingTree(uri, id)) ?: id, "t:${hex(t)}:${hex(id)}", true)
            }
            if (media.isEmpty() && picked.isEmpty()) throw LinkException("PERMISSION_DENIED", "The phone shares no files yet. On the phone, open Files and choose what to share.")
            return media + picked
        }
        if (path.startsWith("m:")) {
            val kind = path.removePrefix("m:")
            return media(kind, "", 0, 5000).first.map { FsEntry(it.name, "i:${it.id}", false, it.size, it.modified) }
        }
        val (tree, id) = treeOf(path)
        return children(tree, id).map { FsEntry(it.name, "t:${hex(tree.toString())}:${hex(it.id)}", it.dir, it.size, it.modified) }
            .sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }

    fun resolve(paths: List<String>): List<Source> = paths.flatMap { p ->
        if (p.startsWith("i:")) {
            val uri = mediaUri(p.removePrefix("i:"))
            describe(listOf(uri)).ifEmpty { notShared() }
        } else {
            val (tree, id) = treeOf(p)
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            val dir = cr.getType(doc) == Document.MIME_TYPE_DIR
            val name = safe(docName(doc) ?: notShared())
            if (dir) ArrayList<Source>().also { walk(tree, id, name, it) } else describe(listOf(doc))
        }
    }

    // ---- media ----

    private val KINDS = mapOf(
        "video" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        "audio" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        "image" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
    )

    fun permission(kind: String) = when {
        Build.VERSION.SDK_INT < 33 -> Manifest.permission.READ_EXTERNAL_STORAGE
        kind == "video" -> Manifest.permission.READ_MEDIA_VIDEO
        kind == "audio" -> Manifest.permission.READ_MEDIA_AUDIO
        else -> Manifest.permission.READ_MEDIA_IMAGES
    }

    fun canRead(kind: String) = c.checkSelfPermission(permission(kind)) == PackageManager.PERMISSION_GRANTED

    /** Item ids are "<kind>:<number>"; anything else is refused. */
    private fun mediaUri(id: String): Uri {
        val kind = id.substringBefore(':')
        val base = KINDS[kind]?.takeIf { canRead(kind) } ?: notShared()
        return ContentUris.withAppendedId(base, id.substringAfter(':').toLongOrNull() ?: notShared())
    }

    fun media(kind: String, query: String, offset: Int, limit: Int): Pair<List<MediaItem>, Int> {
        val base = KINDS[kind] ?: notShared()
        if (!canRead(kind)) throw LinkException("PERMISSION_DENIED", "The phone has not allowed access to its ${kind}s. On the phone, open Media and tap Allow.")
        val visual = kind != "audio"
        val timed = kind != "image"
        val cols = listOfNotNull(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, "duration".takeIf { timed }, "width".takeIf { visual }, "height".takeIf { visual },
        ).toTypedArray()
        val where = "${MediaStore.MediaColumns.SIZE}>0" + if (query.isBlank()) "" else " AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
        val args = if (query.isBlank()) null else arrayOf("%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
        return cr.query(base, cols, where, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use {
            val items = ArrayList<MediaItem>()
            if (it.moveToPosition(offset)) do {
                fun num(n: String) = it.getColumnIndex(n).takeIf { i -> i >= 0 }?.let(it::getLong) ?: 0L
                items += MediaItem("$kind:${it.getLong(0)}", it.getString(1) ?: "?", it.getString(2) ?: "application/octet-stream", it.getLong(3),
                    num("duration"), num("width").toInt(), num("height").toInt(), it.getLong(4) * 1000)
            } while (items.size < limit && it.moveToNext())
            items to it.count
        } ?: (emptyList<MediaItem>() to 0)
    }

    fun openMedia(id: String, offset: Long) = open(mediaUri(id).toString(), offset)

    fun thumbnail(id: String): ByteArray? = runCatching {
        val b = cr.loadThumbnail(mediaUri(id), Size(480, 270), null)
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }.getOrNull()
}
