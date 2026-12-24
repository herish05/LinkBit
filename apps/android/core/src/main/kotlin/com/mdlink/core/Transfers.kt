package com.mdlink.core

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable
enum class State { WAITING, INCOMING, ACTIVE, PAUSED, INTERRUPTED, DONE, REJECTED, CANCELLED, FAILED;
    val finished get() = this == DONE || this == REJECTED || this == CANCELLED || this == FAILED
}

@Serializable
data class TransferRecord(
    val id: String, val peer: String, val peerName: String, val outgoing: Boolean, val files: List<FileMeta>,
    /** Sender only, parallel to `files`. */
    val sources: List<String>, val created: Long, val pull: Long? = null,
    val state: State = State.WAITING, val errorCode: String? = null, val error: String? = null,
    /** Receiver only: where unfinished files are being written. */
    val sinks: List<String?> = List(files.size) { null },
    val finished: List<String?> = List(files.size) { null },
    val bps: Double = 0.0,
)

data class TransferView(
    val id: String, val peer: String, val peerName: String, val outgoing: Boolean, val state: State, val name: String,
    val files: Int, val filesDone: Int, val total: Long, val done: Long, val bps: Double,
    val errorCode: String?, val error: String?, val ref: String?, val created: Long,
    /** The request this answers. */
    val pull: Long? = null,
)

/** Twin of native/core/src/transfer.rs, which documents the protocol. */
class Transfers(private val node: Node) {
    private val host get() = node.host

    private class T(@Volatile var r: TransferRecord) {
        val done = AtomicLong()
        val total = r.files.sumOf { it.size }
        /** Set to end the running attempt. */
        @Volatile var stop = AtomicBoolean(true)
        @Volatile var conn: Conn? = null
        @Volatile var bps = r.bps
        @Volatile var retries = 0
        /** Most bytes the receiver has confirmed. Only this counts as progress, not bytes sent. */
        @Volatile var confirmed = -1L
        /** Held while an attempt writes, so a resume never overlaps it. */
        val running = ReentrantLock()

        fun view() = TransferView(
            r.id, r.peer, r.peerName, r.outgoing, r.state, r.files.first().name.substringBefore('/'), r.files.size,
            r.finished.count { it != null }, total, done.get(), bps, r.errorCode, r.error, r.finished.firstOrNull { it != null }, r.created, r.pull,
        )
        @Synchronized fun edit(f: (TransferRecord) -> TransferRecord) { r = f(r) }
        fun setDone(offsets: List<Long>) = done.set(r.files.indices.sumOf { if (offsets[it] < 0) r.files[it].size else offsets[it] })
    }

    private val all = ConcurrentHashMap<String, T>()

    init {
        for (r in node.host.loadTransfers()) {
            // An unanswered question: the sender will ask again.
            if (r.state == State.INCOMING || r.files.isEmpty()) continue
            val t = T(if (r.state == State.ACTIVE) r.copy(state = State.INTERRUPTED) else r)
            if (r.state == State.DONE) t.done.set(t.total) else if (!r.outgoing && !r.state.finished) t.setDone(offsets(t))
            all[r.id] = t
        }
    }

    fun list() = all.values.map { it.view() }.sortedByDescending { it.created }
    private fun get(peer: String?, id: String) = all[id]?.takeIf { peer == null || it.r.peer == peer }
    private fun missing(m: String): Nothing = throw LinkException("NOT_FOUND", m)

    private fun changed(t: T) {
        host.saveTransfer(t.r.copy(bps = t.bps))
        node.emit(Event.Transfer(t.view()))
    }

    private fun set(t: T, s: State, e: Throwable? = null) {
        synchronized(t) {
            if (t.r.state == State.DONE) return
            t.r = t.r.copy(state = s, errorCode = e?.let(::codeOf), error = e?.let { it.message ?: "unknown error" })
            if (s != State.ACTIVE) { t.stop.set(true); t.conn?.let(node::release); t.conn = null }
        }
        if (!t.r.outgoing && (s == State.CANCELLED || s == State.FAILED)) node.spawn { t.running.withLock { discard(t) } }
        changed(t)
    }

    private fun discard(t: T) {
        t.r.sinks.filterNotNull().forEach { runCatching { host.reopenSink(it)?.discard() } }
        t.edit { it.copy(sinks = it.sinks.map { null }) }
    }

    private fun offsets(t: T) = t.r.files.indices.map { i ->
        if (t.r.finished[i] != null) -1L
        else t.r.sinks[i]?.let { ref -> runCatching { host.reopenSink(ref)?.length() }.getOrNull() }?.coerceAtMost(t.r.files[i].size) ?: 0L
    }

    /** Publishes measured progress four times a second. */
    private fun metered(t: T, f: () -> Unit) {
        val on = AtomicBoolean(true)
        node.spawn {
            var last = t.done.get(); var at = System.nanoTime(); var avg: Double? = null
            while (on.get()) {
                Thread.sleep(250)
                val now = System.nanoTime(); val d = t.done.get()
                val inst = (d - last).coerceAtLeast(0) * 1e9 / (now - at)
                last = d; at = now
                if (!on.get()) break
                avg = avg?.let { it * 0.7 + inst * 0.3 } ?: inst
                t.bps = avg
                node.emit(Event.Transfer(t.view()))
            }
        }
        try { f() } finally { on.set(false) }
    }

    // ---- sending ----

    /** Files for a device that is away wait here and leave when it returns, unless they answer its request. */
    fun send(peer: String, sources: List<Source>, pull: Long? = null): String {
        val dev = host.trusted().find { it.info.id == peer } ?: throw LinkException("NOT_TRUSTED", "this device is not paired")
        if (sources.isEmpty()) missing("there are no files to send")
        if (sources.size > 50_000) throw LinkException("INTERNAL", "too many files for one transfer (limit 50,000)")
        if (pull != null && !node.connected(peer)) throw LinkException("UNREACHABLE", "device is not reachable")
        val t = T(TransferRecord(Pairing.randomHex(16), peer, dev.info.name, true, sources.map { FileMeta(it.name, it.size) },
            sources.map { it.ref }, System.currentTimeMillis(), pull))
        all[t.r.id] = t
        changed(t)
        // Without a connection, `onConnected` offers it later.
        try { offer(t, false) } catch (e: LinkException) { if (pull != null || e.code != "UNREACHABLE") throw e }
        return t.r.id
    }

    private fun offer(t: T, resume: Boolean) = node.send(t.r.peer, Msg.TransferRequest(t.r.id, t.r.files, resume, t.r.pull))

    fun onAccepted(peer: String, m: Msg.TransferAccept) {
        val t = get(peer, m.id)?.takeIf { it.r.outgoing && (it.r.state == State.WAITING || it.r.state == State.INTERRUPTED) } ?: return
        val ok = m.offsets.size == t.r.files.size && m.offsets.indices.all { m.offsets[it] in -1..t.r.files[it].size }
        if (!ok) return set(t, State.FAILED, LinkException("PROTOCOL", "bad resume offsets"))
        t.setDone(m.offsets)
        if (t.done.get() > t.confirmed) { t.confirmed = t.done.get(); t.retries = 0 }
        val stop = AtomicBoolean(false)
        t.edit { r -> r.copy(finished = r.sources.mapIndexed { i, s -> s.takeIf { m.offsets[i] < 0 } }) }
        // It finished earlier, but the confirmation was lost.
        if (m.offsets.all { it < 0 }) return set(t, State.DONE)
        synchronized(t) { t.stop = stop; t.r = t.r.copy(state = State.ACTIVE, errorCode = null, error = null) }
        changed(t)
        node.spawn {
            try {
                metered(t) { push(t, m.offsets, stop) }
                set(t, State.DONE)
            } catch (e: Exception) {
                if (stop.get()) return@spawn // Paused or cancelled; the state is already set.
                retryOrFail(t, e)
            }
        }
    }

    /** Network trouble is retried; problems a retry cannot fix are not. */
    private fun retryOrFail(t: T, e: Exception) {
        val n = ++t.retries
        if (codeOf(e) !in setOf("CONNECTION_LOST", "TIMEOUT", "UNREACHABLE", "CHECKSUM") || n > 5) {
            runCatching { node.send(t.r.peer, Msg.TransferCancel(t.r.id)) }
            return set(t, State.FAILED, e)
        }
        set(t, State.INTERRUPTED, e)
        Thread.sleep(500L * n)
        // Without a session, onConnected continues once the device returns.
        if (t.r.state == State.INTERRUPTED && node.connected(t.r.peer)) runCatching { offer(t, true) }
    }

    private fun push(t: T, offsets: List<Long>, stop: AtomicBoolean) {
        val left = t.total - t.done.get()
        val s = node.sessionFor(t.r.peer, left)
        val c = node.openChannel(s)
        synchronized(t) { if (stop.get()) { node.release(c); throw LinkException("CANCELLED", "cancelled") }; t.conn = c }
        val started = System.nanoTime()
        try {
            c.timeout(60_000)
            c.writer.msg(Msg.TransferStart(t.r.id))
            // Results arrive while we are still sending.
            val result = java.util.concurrent.CompletableFuture<Throwable?>()
            node.spawn {
                var failed: Throwable? = null
                try {
                    loop@ while (true) when (val m = readPatiently(c, stop)) {
                        is Msg.FileResult -> if (m.ok) t.edit { r -> r.copy(finished = r.finished.toMutableList().also { it[m.index] = r.sources[m.index] }) }
                            else failed = LinkException("CHECKSUM", m.error)
                        is Msg.TransferComplete -> break@loop
                        else -> throw LinkException("PROTOCOL", "unexpected message during transfer")
                    }
                } catch (e: Throwable) { failed = e }
                result.complete(failed)
            }
            // Disk and hashing on their own thread, so reading overlaps with sending.
            val chunk = 1 shl 20
            val free = ArrayBlockingQueue<ByteArray>(4).apply { repeat(4) { add(ByteArray(chunk)) } }
            val ready = ArrayBlockingQueue<Any>(8)
            node.spawn {
                try { readAll(t, offsets, stop, free) { ready.put(it) } ; ready.put(Msg.TransferComplete(t.r.id)) } catch (e: Throwable) { ready.put(e) }
            }
            try {
                while (true) {
                    if (stop.get()) throw LinkException("CANCELLED", "cancelled")
                    when (val x = ready.poll(1, TimeUnit.SECONDS) ?: continue) {
                        is Chunk -> { c.writer.data(x.b, x.n); t.done.addAndGet(x.n.toLong()); free.put(x.b) }
                        is Msg -> { c.writer.msg(x); if (x is Msg.TransferComplete) break }
                        is Throwable -> throw x
                    }
                }
            } catch (e: java.io.IOException) {
                // Prefer the peer's explanation over our broken pipe.
                if (e !is LinkException) runCatching { result.get(2, TimeUnit.SECONDS) }.getOrNull()?.takeIf { it is LinkException }?.let { throw it }
                throw e
            } finally {
                if (stop.get()) free.offer(ByteArray(0))
            }
            result.get()?.let { throw it }
            val bps = left * 1e9 / (System.nanoTime() - started)
            t.bps = bps
            if (left > 16 shl 20) node.recordSpeed(t.r.peer, s.transport, bps)
        } finally {
            node.release(c)
        }
    }

    /** The receiver is silent while a huge file is under way, which is not an error. */
    private fun readPatiently(c: Conn, stop: AtomicBoolean): Msg {
        c.timeout(0)
        val m = c.reader.msg()
        if (stop.get()) throw LinkException("CANCELLED", "cancelled")
        return m
    }

    private class Chunk(val b: ByteArray, val n: Int)

    private fun readAll(t: T, offsets: List<Long>, stop: AtomicBoolean, free: ArrayBlockingQueue<ByteArray>, out: (Any) -> Unit) {
        for (i in offsets.indices) {
            val offset = offsets[i]
            if (offset < 0) continue
            val f = t.r.files[i]
            val gone = { LinkException("NOT_FOUND", "${f.name} changed or was removed while sending") }
            val hash = MessageDigest.getInstance("SHA-256")
            val src = Source(t.r.sources[i], f.name, f.size)
            val input = try { host.open(src, 0) } catch (e: java.io.FileNotFoundException) { throw gone() }
            input.use { s ->
                // The checksum always covers the whole file, including the part sent earlier.
                var pos = 0L
                val skip = ByteArray(256 shl 10)
                while (pos < offset) {
                    val n = s.read(skip, 0, minOf(skip.size.toLong(), offset - pos).toInt())
                    if (n < 0) throw gone()
                    hash.update(skip, 0, n); pos += n
                }
                out(Msg.FileBegin(i, offset))
                while (pos < f.size) {
                    var b: ByteArray? = null
                    while (b == null) { if (stop.get()) return; b = free.poll(1, TimeUnit.SECONDS) }
                    if (b.isEmpty()) return
                    var n = 0
                    val want = minOf(b.size.toLong(), f.size - pos).toInt()
                    while (n < want) { val r = s.read(b, n, want - n); if (r < 0) throw gone(); n += r }
                    hash.update(b, 0, n); pos += n
                    out(Chunk(b, n))
                }
            }
            out(Msg.FileEnd(i, hash.digest().hex()))
        }
    }

    // ---- receiving ----

    fun onRequest(peer: String, m: Msg.TransferRequest) {
        val reject = { why: String -> node.spawn { node.send(peer, Msg.TransferReject(m.id, why)) } }
        all[m.id]?.let { t ->
            if (t.r.peer != peer || t.r.outgoing || t.r.files != m.files) return reject("CONFLICT")
            return when (t.r.state) {
                State.INCOMING -> {}
                State.CANCELLED, State.REJECTED, State.FAILED -> reject("CANCELLED")
                else -> node.spawn { accept(t) }
            }
        }
        var sum = 0L
        val valid = m.id.length == 32 && m.id.all { it in '0'..'9' || it in 'a'..'f' } && m.files.size in 1..50_000 &&
            m.files.all { f -> Names.sanitize(f.name) != null && f.size >= 0 && (sum + f.size >= sum).also { sum += f.size } }
        if (!valid) return reject("INVALID")
        val dev = host.trusted().find { it.info.id == peer } ?: return reject("NOT_TRUSTED")
        val askedFor = m.pull != null && pullMatches(m.pull, peer)
        val t = T(TransferRecord(m.id, peer, dev.info.name, false, m.files, emptyList(), System.currentTimeMillis(), m.pull, State.INCOMING))
        all[m.id] = t
        if (dev.autoAccept || askedFor) node.spawn { accept(t) } else node.emit(Event.Transfer(t.view()))
    }

    private fun pullMatches(req: Long, peer: String) = node.pulls.remove(req, peer)

    private fun accept(t: T) {
        // The sender may have lost the connection before we noticed.
        if (t.r.state == State.ACTIVE) set(t, State.INTERRUPTED)
        t.running.withLock {
            val o = offsets(t)
            t.setDone(o)
            val needed = t.total - t.done.get()
            if (host.freeBytes() <= needed) {
                set(t, State.FAILED, LinkException("INSUFFICIENT_STORAGE", "not enough free storage for this transfer"))
                node.send(t.r.peer, Msg.TransferReject(t.r.id, "INSUFFICIENT_STORAGE"))
                return
            }
            set(t, State.WAITING) // Becomes ACTIVE when the data channel arrives.
            node.send(t.r.peer, Msg.TransferAccept(t.r.id, o))
        }
    }

    /** The user's answer to an incoming transfer. */
    fun answer(id: String, yes: Boolean) {
        val t = get(null, id)?.takeIf { it.r.state == State.INCOMING } ?: missing("this transfer is no longer waiting")
        if (yes) return accept(t)
        set(t, State.REJECTED)
        node.send(t.r.peer, Msg.TransferReject(id, "DECLINED"))
    }

    fun onRejected(peer: String, m: Msg.TransferReject) {
        val t = get(peer, m.id)?.takeIf { it.r.outgoing && !it.r.state.finished } ?: return
        when (m.reason) {
            "DECLINED" -> set(t, State.REJECTED)
            "CANCELLED" -> set(t, State.CANCELLED)
            "INSUFFICIENT_STORAGE" -> set(t, State.FAILED, LinkException(m.reason, "the other device does not have enough free storage"))
            else -> set(t, State.FAILED, LinkException(m.reason, "the other device refused the transfer"))
        }
    }

    internal fun receive(id: String, c: Conn) {
        val t = get(c.peerId, id)?.takeIf { !it.r.outgoing } ?: return c.refuse(LinkException("NOT_FOUND", "this transfer was not accepted"))
        t.running.withLock {
            val stop = AtomicBoolean(false)
            synchronized(t) {
                if (t.r.state != State.WAITING) return c.refuse(LinkException("NOT_FOUND", "this transfer was not accepted"))
                t.stop = stop
                t.conn = c
                t.r = t.r.copy(state = State.ACTIVE)
            }
            changed(t)
            val started = System.nanoTime()
            val left = t.total - t.done.get()
            try {
                c.timeout(60_000)
                metered(t) { writeFiles(t, c, stop) }
                if (t.r.finished.all { it != null }) {
                    t.bps = left * 1e9 / (System.nanoTime() - started).coerceAtLeast(1)
                    c.writer.msg(Msg.TransferComplete(id))
                    runCatching { c.reader.next() } // Let the sender read it before we close.
                    set(t, State.DONE)
                } else {
                    set(t, State.INTERRUPTED, LinkException("CHECKSUM", "a file arrived damaged and will be sent again"))
                    c.writer.msg(Msg.TransferComplete(id))
                }
            } catch (e: Exception) {
                if (stop.get()) return
                val code = codeOf(e)
                runCatching { c.writer.msg(Msg.Error(code, e.message ?: code)) }
                set(t, if (code == "CONNECTION_LOST" || code == "TIMEOUT") State.INTERRUPTED else State.FAILED, e)
            }
        }
    }

    /** Trouble with local storage must not look like a lost connection, which would be retried. */
    private fun <R> disk(f: () -> R): R = try { f() } catch (e: LinkException) { throw e } catch (e: java.io.IOException) {
        if (e.message?.contains("ENOSPC") == true) throw LinkException("INSUFFICIENT_STORAGE", "the phone is full", e)
        throw LinkException("STORAGE", "the phone could not save the file (${e.message})", e)
    }

    private fun writeFiles(t: T, c: Conn, stop: AtomicBoolean) {
        fun bad(m: String): Nothing = throw LinkException("PROTOCOL", m)
        var sink: Sink? = null
        var out: java.io.OutputStream? = null
        var index = -1
        var len = 0L
        var hash = MessageDigest.getInstance("SHA-256")
        try {
            while (true) when (val f = c.reader.next()) {
                is Frame.Data -> {
                    val o = out ?: bad("data outside a file")
                    if (stop.get()) throw LinkException("CANCELLED", "cancelled")
                    len += f.length
                    if (len > t.r.files[index].size) bad("more data than announced")
                    disk { o.write(f.bytes, 0, f.length) }
                    hash.update(f.bytes, 0, f.length)
                    t.done.addAndGet(f.length.toLong())
                }
                is Frame.Message -> when (val m = f.msg) {
                    is Msg.FileBegin -> {
                        val meta = t.r.files.getOrNull(m.index) ?: bad("bad file index")
                        if (out != null || t.r.finished[m.index] != null || m.offset !in 0..meta.size) bad("unexpected FILE_BEGIN")
                        index = m.index
                        val s = disk { t.r.sinks[index]?.let { host.reopenSink(it) } ?: host.createSink(Names.sanitize(meta.name)!!, meta.size) }.also { new ->
                            t.edit { r -> r.copy(sinks = r.sinks.toMutableList().also { it[index] = new.ref }) }
                            // Remember big files now, so a crash can still resume them.
                            if (meta.size > 4 shl 20) host.saveTransfer(t.r)
                        }
                        if (disk { s.length() } < m.offset) bad("resume offset is beyond the data received")
                        hash = MessageDigest.getInstance("SHA-256")
                        if (m.offset > 0) s.read().use { input ->
                            val b = ByteArray(256 shl 10)
                            var pos = 0L
                            while (pos < m.offset) {
                                val n = input.read(b, 0, minOf(b.size.toLong(), m.offset - pos).toInt())
                                if (n < 0) bad("partial file is shorter than expected")
                                hash.update(b, 0, n); pos += n
                            }
                        }
                        sink = s
                        len = m.offset
                        out = disk { s.append(m.offset) }
                    }
                    is Msg.FileEnd -> {
                        val s = sink
                        if (out == null || s == null || m.index != index) bad("unexpected FILE_END")
                        disk { out!!.close() }
                        out = null
                        val good = len == t.r.files[index].size && hash.digest().hex() == m.sha256
                        val i = index
                        val ref = if (good) disk { s.commit() } else { s.discard(); t.done.addAndGet(-len); null }
                        t.edit { r -> r.copy(sinks = r.sinks.toMutableList().also { it[i] = null }, finished = r.finished.toMutableList().also { it[i] = ref }) }
                        c.writer.msg(Msg.FileResult(i, good, if (good) "" else "the file arrived damaged"))
                    }
                    is Msg.TransferComplete -> if (out == null) return else bad("transfer ended inside a file")
                    is Msg.Error -> throw LinkException(m.code, m.message)
                    else -> bad("unexpected message during transfer")
                }
            }
        } finally {
            runCatching { out?.close() }
        }
    }

    // ---- control ----

    fun pause(id: String) {
        val t = get(null, id)?.takeIf { it.r.state in setOf(State.ACTIVE, State.INTERRUPTED, State.WAITING) } ?: missing("this transfer is not running")
        set(t, State.PAUSED)
        runCatching { node.send(t.r.peer, Msg.TransferPause(id)) }
    }

    fun resume(id: String) {
        val t = get(null, id)?.takeIf { it.r.state == State.PAUSED || it.r.state == State.INTERRUPTED } ?: missing("this transfer cannot be resumed")
        if (!node.connected(t.r.peer)) throw LinkException("UNREACHABLE", "device is not reachable")
        if (t.r.outgoing) { set(t, State.WAITING); offer(t, true) } else node.send(t.r.peer, Msg.TransferResume(id))
    }

    fun cancel(id: String) {
        val t = get(null, id)?.takeIf { !it.r.state.finished } ?: missing("this transfer has already finished")
        set(t, State.CANCELLED)
        runCatching { node.send(t.r.peer, Msg.TransferCancel(id)) }
    }

    /** Forgets finished transfers and returns their ids. Received files stay. */
    fun clearHistory(): List<String> = all.values.filter { it.r.state.finished }.map { it.r.id }.onEach { all.remove(it) }

    fun onPause(peer: String, id: String) { get(peer, id)?.takeIf { !it.r.state.finished }?.let { set(it, State.PAUSED) } }
    fun onCancel(peer: String, id: String) { get(peer, id)?.takeIf { !it.r.state.finished }?.let { set(it, State.CANCELLED) } }
    fun onResume(peer: String, id: String) {
        val t = get(peer, id)?.takeIf { it.r.outgoing && (it.r.state == State.PAUSED || it.r.state == State.INTERRUPTED) } ?: return
        set(t, State.WAITING)
        node.spawn { offer(t, true) }
    }

    /** A device came back: continue what was cut off. */
    internal fun onConnected(peer: String) {
        all.values.filter { it.r.peer == peer && it.r.outgoing && (it.r.state == State.INTERRUPTED || it.r.state == State.WAITING) }
            .forEach { t -> t.retries = 0; node.spawn { offer(t, true) } }
    }

    internal fun stopAll(peer: String) = all.values.filter { it.r.peer == peer && !it.r.state.finished }.forEach { set(it, State.CANCELLED) }
}
