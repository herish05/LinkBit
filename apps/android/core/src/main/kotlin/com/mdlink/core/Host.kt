package com.mdlink.core

import kotlinx.serialization.Serializable
import java.io.InputStream
import java.io.OutputStream

data class Trusted(val info: DeviceInfo, val autoAccept: Boolean, val endpoint: String?)

/** Something to send. `ref` is persisted, so it must stay valid across restarts. */
@Serializable
data class Source(val ref: String, val name: String, val size: Long)

/** Destination of one incoming file, invisible to other apps until [commit]. */
interface Sink {
    val ref: String
    fun length(): Long
    fun read(): InputStream
    /** Cuts the file to `offset` and appends from there. */
    fun append(offset: Long): OutputStream
    /** Publishes the file and returns a reference that can be opened. */
    fun commit(): String
    fun discard()
}

/** Everything the protocol needs from the platform. Called on worker threads. */
interface Host {
    val identity: TlsIdentity
    fun me(): DeviceInfo
    fun addresses(): List<String>

    fun trusted(): List<Trusted>
    fun trust(d: DeviceInfo)
    fun forget(id: String)
    fun seen(d: DeviceInfo, endpoint: String?)

    fun loadTransfers(): List<TransferRecord>
    fun saveTransfer(t: TransferRecord)

    fun open(s: Source, offset: Long): InputStream
    /** `name` is already sanitised; may contain '/'. */
    fun createSink(name: String, size: Long): Sink
    fun reopenSink(ref: String): Sink?
    fun freeBytes(): Long

    fun listFiles(path: String): List<FsEntry>
    fun resolveShared(paths: List<String>): List<Source>
    fun listMedia(kind: String, query: String, offset: Int, limit: Int): Pair<List<MediaItem>, Int>
    fun openMedia(id: String, offset: Long): InputStream
    fun thumbnail(id: String): ByteArray?

    fun status(): Msg.DeviceStatus
    fun screenRequested(peer: String, m: Msg.StartScreenStream)
    fun screenStopped(peer: String)
    fun remoteInput(peer: String, m: Msg.RemoteInput)
    /** Make a loud sound so the owner can find this phone, or stop. */
    fun ring(peer: String, on: Boolean)
    /** Press a button of a notification, answer it, or dismiss it. */
    fun noteAct(peer: String, m: Msg.NotificationAct)
    fun mediaControl(peer: String, m: Msg.MediaControl)
    /** Take a "photo" or "scan" and send it with [Msg.Capture.req] as its pull number, or refuse with [Node.refuse]. */
    fun capture(peer: String, m: Msg.Capture)

    fun onEvent(e: Event)
}

sealed interface Event {
    data object Devices : Event
    data class Transfer(val t: TransferView) : Event
    data class PairingCode(val device: DeviceInfo, val code: String) : Event
    data class Paired(val device: DeviceInfo) : Event
    data class PairingFailed(val code: String, val message: String) : Event
    data class Clipboard(val from: String, val text: String) : Event
    /** A PNG or JPEG file that was copied on the computer. */
    class Picture(val from: String, val mime: String, val data: ByteArray) : Event
    /** Whether this phone may move the computer's mouse: "allowed", "asking", "denied" or "unsupported". */
    data class Pointer(val from: String, val state: String) : Event
    /** Another device holds something that can be dropped here; [id] 0 means no longer. */
    data class Hand(val from: String, val id: Long, val what: String) : Event
    /** An open hand is in front of that device: something may be held there soon. */
    data class HandNear(val from: String) : Event
    /** Another device took what is held here. */
    data class HandTaken(val by: String) : Event
    data class OpenLink(val from: String, val url: String) : Event
    data class Notice(val code: String, val message: String) : Event
}

enum class Transport { USB, NETWORK }

data class Link(val transport: Transport, val address: String, val rttMs: Double?, val bps: Double?)

/** Twin of native/core/src/names.rs. */
object Names {
    fun webLink(url: String): Boolean {
        val p = listOf("https://", "http://").firstOrNull { url.startsWith(it, true) } ?: return false
        return url.toByteArray().size <= 4096 && url.getOrNull(p.length)?.let { it.isLetterOrDigit() || it == '[' } == true &&
            url.none { it.isWhitespace() || it.isISOControl() || it in "\"<>\\^`{|}" }
    }

    fun sanitize(name: String): String? {
        if (name.isEmpty() || name.length > 2048 || name.startsWith('/') || '\u0000' in name) return null
        return name.split('/').map { part ->
            if (part.isEmpty() || part == "." || part == "..") return null
            var c = part.map { if (it.isISOControl() || it in "\\:*?\"<>|") '_' else it }.joinToString("").trimEnd('.', ' ')
            if (c.isEmpty()) return null
            while (c.encodeToByteArray().size > 240) c = c.dropLast(if (c.last().isLowSurrogate()) 2 else 1)
            c
        }.joinToString("/")
    }
}

/** Twin of native/core/src/select.rs. */
object Selector {
    data class Candidate(val transport: Transport, val bps: Double?, val rttMs: Double?, val drops: Int)

    fun score(c: Candidate): Double {
        val bps = c.bps ?: if (c.transport == Transport.USB) 30e6 else 20e6
        return bps * Math.pow(0.75, minOf(c.drops, 8).toDouble()) / (1 + (c.rttMs ?: 10.0) / 200)
    }

    fun best(all: List<Candidate>): Int? = all.indices.maxByOrNull { score(all[it]) }
}
