package com.mdlink.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

/** Twin of native/core/src/wire.rs. See docs/COMMUNICATION_PROTOCOL.md. */
object Wire {
    const val VERSION = 1
    const val MIN_VERSION = 1
    const val DEFAULT_PORT = 47800
    /** `adb reverse` maps this port on the phone's loopback to the desktop. */
    const val USB_LOOPBACK_PORT = 47810
    const val MAX_JSON = 8 shl 20
    /** How long something grabbed by hand can be dropped on another device. */
    const val HOLD_SECONDS = 30
    /** Bytes of a clipboard picture. Its base64 form still fits in one message. */
    const val MAX_PICTURE = 5 shl 20
    /** Limit until the peer has proven it is a paired device. */
    const val MAX_JSON_UNTRUSTED = 16 shl 10
    const val MAX_DATA = 4 shl 20

    val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        serializersModule = SerializersModule {
            polymorphic(Msg::class) { defaultDeserializer { Msg.Unknown.serializer() } }
        }
    }
}

@Serializable
data class DeviceInfo(val id: String, val name: String, val kind: String, val os: String)

@Serializable
enum class Role {
    @SerialName("control") CONTROL,
    @SerialName("pair") PAIR,
    @SerialName("channel") CHANNEL,
}

@Serializable
data class FileMeta(val name: String, val size: Long)

@Serializable
data class FsEntry(val name: String, val path: String, val dir: Boolean, val size: Long = 0, val modified: Long = 0)

@Serializable
data class MediaItem(
    val id: String, val name: String, val mime: String, val size: Long,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val width: Int = 0, val height: Int = 0, val modified: Long = 0,
)

/** A notification on this phone; native/core/src/wire.rs describes the fields. */
@Serializable
data class Note(
    val id: String, val app: String, @SerialName("package") val pkg: String, val title: String = "", val text: String = "", val time: Long,
    val icon: String? = null, val actions: List<NoteAction> = emptyList(), val call: Boolean = false, val silent: Boolean = false,
)
@Serializable data class NoteAction(val title: String, val reply: Boolean = false)
@Serializable
data class NowPlaying(
    val app: String, val title: String = "", val artist: String = "", val playing: Boolean,
    @SerialName("position_ms") val positionMs: Long = 0, @SerialName("duration_ms") val durationMs: Long = 0, val art: String? = null,
)

@Serializable
sealed class Msg {
    @Serializable @SerialName("HELLO")
    data class Hello(val v: Int, @SerialName("min_v") val minV: Int, val role: Role, val device: DeviceInfo, val channel: String? = null) : Msg()
    @Serializable @SerialName("HELLO_OK") data class HelloOk(val v: Int, val device: DeviceInfo) : Msg()
    @Serializable @SerialName("ERROR") data class Error(val code: String, val message: String) : Msg()

    @Serializable @SerialName("PAIR_QR") data class PairQr(val proof: String) : Msg()
    @Serializable @SerialName("PAIR_QR_OK") data class PairQrOk(val proof: String) : Msg()
    @Serializable @SerialName("PAIR_COMMIT") data class PairCommit(val commit: String) : Msg()
    @Serializable @SerialName("PAIR_NONCE") data class PairNonce(val nonce: String) : Msg()
    @Serializable @SerialName("PAIR_REVEAL") data class PairReveal(val nonce: String) : Msg()
    @Serializable @SerialName("PAIR_CONFIRM") data class PairConfirm(val accept: Boolean) : Msg()

    @Serializable @SerialName("PING") data class Ping(val t: Long) : Msg()
    @Serializable @SerialName("PONG") data class Pong(val t: Long) : Msg()
    @Serializable @SerialName("DEVICE_STATUS")
    data class DeviceStatus(
        val battery: Int? = null, val charging: Boolean? = null,
        @SerialName("free_bytes") val freeBytes: Long? = null,
        @SerialName("remote_input") val remoteInput: Boolean = false,
    ) : Msg()
    @Serializable @SerialName("UNPAIR") data object Unpair : Msg()
    @Serializable @SerialName("DISCONNECT") data object Disconnect : Msg()
    @Serializable @SerialName("OPEN_CHANNEL") data class OpenChannel(val channel: String) : Msg()
    @Serializable @SerialName("TRANSFER_REQUEST")
    data class TransferRequest(val id: String, val files: List<FileMeta>, val resume: Boolean = false, val pull: Long? = null) : Msg()
    @Serializable @SerialName("TRANSFER_ACCEPT") data class TransferAccept(val id: String, val offsets: List<Long>) : Msg()
    @Serializable @SerialName("TRANSFER_REJECT") data class TransferReject(val id: String, val reason: String) : Msg()
    @Serializable @SerialName("TRANSFER_PAUSE") data class TransferPause(val id: String) : Msg()
    @Serializable @SerialName("TRANSFER_RESUME") data class TransferResume(val id: String) : Msg()
    @Serializable @SerialName("TRANSFER_CANCEL") data class TransferCancel(val id: String) : Msg()
    @Serializable @SerialName("CLIPBOARD_UPDATE") data class ClipboardUpdate(val text: String) : Msg()
    @Serializable @SerialName("CLIPBOARD_IMAGE") data class ClipboardImage(val mime: String, val data: String) : Msg()
    @Serializable @SerialName("CAPTURE") data class Capture(val req: Long, val kind: String) : Msg()
    /** Something is held in the hand there for [Wire.HOLD_SECONDS]; [id] 0 means no longer. */
    @Serializable @SerialName("HAND_HOLD") data class HandHold(val id: Long, val what: String = "") : Msg()
    /** An open hand is in front of that device: get the camera ready. */
    @Serializable @SerialName("HAND_NEAR") data object HandNear : Msg()
    @Serializable @SerialName("HAND_TAKE") data class HandTake(val req: Long, val id: Long) : Msg()
    @Serializable @SerialName("POINTER") data class Pointer(val action: String, val dx: Float = 0f, val dy: Float = 0f, val text: String = "") : Msg()
    @Serializable @SerialName("POINTER_STATE") data class PointerState(val state: String) : Msg()
    @Serializable @SerialName("OPEN_LINK") data class OpenLink(val url: String) : Msg()
    @Serializable @SerialName("RING") data class Ring(val on: Boolean) : Msg()
    @Serializable @SerialName("NOTIFICATION") data class Notification(val note: Note) : Msg()
    @Serializable @SerialName("NOTIFICATION_GONE") data class NotificationGone(val id: String) : Msg()
    @Serializable @SerialName("NOTIFICATION_ACT") data class NotificationAct(val id: String, val action: Int, val text: String = "") : Msg()
    @Serializable @SerialName("NOW_PLAYING") data class Playing(val media: NowPlaying? = null) : Msg()
    @Serializable @SerialName("MEDIA_CONTROL") data class MediaControl(val action: String, @SerialName("position_ms") val positionMs: Long = 0) : Msg()
    @Serializable @SerialName("FS_LIST") data class FsList(val req: Long, val path: String) : Msg()
    @Serializable @SerialName("FS_ENTRIES") data class FsEntries(val req: Long, val entries: List<FsEntry>, val error: String? = null) : Msg()
    @Serializable @SerialName("FS_PULL") data class FsPull(val req: Long, val paths: List<String>) : Msg()
    @Serializable @SerialName("MEDIA_LIST")
    data class MediaList(val req: Long, val kind: String, val query: String, val offset: Int, val limit: Int) : Msg()
    @Serializable @SerialName("MEDIA_ITEMS")
    data class MediaItems(val req: Long, val items: List<MediaItem>, val total: Int, val error: String? = null) : Msg()
    @Serializable @SerialName("START_MEDIA_STREAM") data class StartMediaStream(val item: MediaItem) : Msg()
    @Serializable @SerialName("STOP_MEDIA_STREAM") data object StopMediaStream : Msg()
    @Serializable @SerialName("START_SCREEN_STREAM")
    data class StartScreenStream(@SerialName("max_size") val maxSize: Int, val fps: Int, val bitrate: Int, val audio: Boolean) : Msg()
    @Serializable @SerialName("STOP_SCREEN_STREAM") data object StopScreenStream : Msg()
    @Serializable @SerialName("SCREEN_STATE") data class ScreenState(val state: String, val detail: String = "") : Msg()
    @Serializable @SerialName("REMOTE_INPUT")
    data class RemoteInput(
        val action: String, val x: Float = 0f, val y: Float = 0f, val x2: Float = 0f, val y2: Float = 0f,
        val ms: Int = 0, val text: String = "",
    ) : Msg()

    @Serializable @SerialName("TRANSFER_START") data class TransferStart(val id: String) : Msg()
    @Serializable @SerialName("FILE_BEGIN") data class FileBegin(val index: Int, val offset: Long) : Msg()
    @Serializable @SerialName("FILE_END") data class FileEnd(val index: Int, val sha256: String) : Msg()
    @Serializable @SerialName("FILE_RESULT") data class FileResult(val index: Int, val ok: Boolean, val error: String = "") : Msg()
    @Serializable @SerialName("TRANSFER_COMPLETE") data class TransferComplete(val id: String) : Msg()
    @Serializable @SerialName("MEDIA_READ") data class MediaRead(val item: String, val offset: Long, val length: Long) : Msg()
    @Serializable @SerialName("MEDIA_END") data object MediaEnd : Msg()
    @Serializable @SerialName("THUMB_READ") data class ThumbRead(val item: String) : Msg()
    @Serializable @SerialName("SCREEN_STREAM")
    data class ScreenStream(val width: Int, val height: Int, val codec: String, val audio: Boolean) : Msg()
    @Serializable @SerialName("PROBE_START") data object ProbeStart : Msg()
    @Serializable @SerialName("PROBE_END") data object ProbeEnd : Msg()
    @Serializable @SerialName("PROBE_RESULT") data class ProbeResult(val bytes: Long, val micros: Long) : Msg()

    /** Anything a newer peer sends that we do not know; ignored. */
    @Serializable @SerialName("UNKNOWN") data object Unknown : Msg()
}

/** `code` is stable and shared with the desktop; the UI maps it to advice. */
class LinkException(val code: String, message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

fun codeOf(e: Throwable): String = when (e) {
    is LinkException -> e.code
    is java.net.SocketTimeoutException -> "TIMEOUT"
    is javax.net.ssl.SSLException -> "CONNECTION_LOST"
    is java.io.IOException -> if (e.message?.contains("ENOSPC") == true) "INSUFFICIENT_STORAGE" else "CONNECTION_LOST"
    is SecurityException -> "PERMISSION_DENIED"
    is kotlinx.serialization.SerializationException -> "PROTOCOL"
    else -> "INTERNAL"
}

sealed interface Frame {
    @JvmInline value class Message(val msg: Msg) : Frame
    /** `bytes` is reused by the reader: consume it before reading the next frame. */
    class Data(val bytes: ByteArray, val length: Int) : Frame
}

class FrameReader(input: InputStream) {
    private val s = DataInputStream(input)
    private var buf = ByteArray(0)
    @Volatile var maxJson = Wire.MAX_JSON_UNTRUSTED

    fun next(): Frame {
        val kind = s.readUnsignedByte()
        val len = s.readInt().toLong() and 0xffffffffL
        val max = when (kind) {
            1 -> maxJson
            2 -> Wire.MAX_DATA
            else -> throw LinkException("PROTOCOL", "unknown frame kind $kind")
        }
        // Checked before allocating, so a hostile length cannot exhaust memory.
        if (len > max) throw LinkException("PROTOCOL", "frame of $len bytes exceeds $max")
        val n = len.toInt()
        if (kind == 2) {
            if (buf.size < n) buf = ByteArray(n)
            s.readFully(buf, 0, n)
            return Frame.Data(buf, n)
        }
        val b = ByteArray(n)
        s.readFully(b)
        return Frame.Message(Wire.json.decodeFromString(Msg.serializer(), b.decodeToString()))
    }

    /** Next message; a peer ERROR is thrown. */
    fun msg(): Msg = when (val f = next()) {
        is Frame.Data -> throw LinkException("PROTOCOL", "unexpected data frame")
        is Frame.Message -> (f.msg as? Msg.Error)?.let { throw LinkException(it.code, it.message) } ?: f.msg
    }
}

class FrameWriter(private val out: OutputStream) {
    private fun header(kind: Int, len: Int) =
        byteArrayOf(kind.toByte(), (len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())

    @Synchronized fun msg(m: Msg) {
        val b = Wire.json.encodeToString(Msg.serializer(), m).encodeToByteArray()
        out.write(header(1, b.size) + b)
        out.flush()
    }

    @Synchronized fun data(b: ByteArray, len: Int = b.size) {
        out.write(header(2, len))
        out.write(b, 0, len)
    }

    @Synchronized fun flush() = out.flush()
}
