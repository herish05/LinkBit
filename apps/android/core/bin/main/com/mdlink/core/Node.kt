package com.mdlink.core

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Twin of native/core/src/node.rs: listener, sessions, trust, pairing, routing. */
class Node(val host: Host, port: Int = Wire.DEFAULT_PORT, private val usbPort: Int? = Wire.USB_LOOPBACK_PORT) : AutoCloseable {
    internal val pool = Executors.newCachedThreadPool { r -> Thread(r, "mdlink").apply { isDaemon = true } }
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mdlink-timer").apply { isDaemon = true } }
    private val server = runCatching { ServerSocket(port) }.getOrElse { ServerSocket(0) }
    val port: Int get() = server.localPort
    val transfers = Transfers(this)

    internal class Session(val peer: String, val conn: Conn, val dialled: Boolean) {
        val transport = if (conn.overUsb) Transport.USB else Transport.NETWORK
        val opened = System.nanoTime()
        val out = ArrayBlockingQueue<Msg>(512)
        @Volatile var rtt: Double? = null
        @Volatile var closing = false
        fun send(m: Msg) {
            if (closing || !out.offer(m, 5, TimeUnit.SECONDS)) throw LinkException("UNREACHABLE", "device is not reachable")
        }
    }

    private class Stat { var bps: Double? = null; val drops = ArrayDeque<Long>() }
    private class Waiter(val peer: String, val f: CompletableFuture<Conn> = CompletableFuture())

    private val sessions = CopyOnWriteArrayList<Session>()
    private val stats = HashMap<Pair<String, Transport>, Stat>()
    private val nearby = ConcurrentHashMap<String, Pair<DeviceInfo, List<InetSocketAddress>>>()
    private val held: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val dialling: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val waiting = ConcurrentHashMap<String, Waiter>()
    private val requests = ConcurrentHashMap<Long, Pair<String, CompletableFuture<Msg>>>()
    internal val pulls = ConcurrentHashMap<Long, String>()
    private val nextReq = AtomicLong(1)
    private class Held(val id: Long, val source: () -> Source, val at: Long)
    /** What was grabbed here, until another device takes it. */
    private val inHand = java.util.concurrent.atomic.AtomicReference<Held?>()
    private val channels = ConcurrentHashMap<Conn, String>()
    private var qr: Pair<String, Long>? = null
    private val sas = java.util.concurrent.atomic.AtomicReference<CompletableFuture<Boolean>?>()
    private val pairFailures = ArrayDeque<Long>()
    @Volatile private var closed = false
    /** An unpaired computer answering on the USB cable, if any. */
    @Volatile var usbStranger: DeviceInfo? = null; private set

    init {
        pool.execute(::listen)
        timer.scheduleWithFixedDelay({ runCatching { dialMissing() } }, 0, 3, TimeUnit.SECONDS)
        timer.scheduleWithFixedDelay({ runCatching { broadcastStatus() } }, 30, 30, TimeUnit.SECONDS)
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        sessions.forEach { it.conn.close() }
        channels.keys.forEach { it.close() }
        timer.shutdownNow()
        pool.shutdownNow()
    }

    fun spawn(f: () -> Unit) {
        if (!closed) runCatching { pool.execute { runCatching(f) } }
    }

    fun emit(e: Event) = host.onEvent(e)
    fun isTrusted(id: String) = host.trusted().any { it.info.id == id }

    // ---- incoming ----

    private fun listen() {
        // Bounds the work strangers can cause before authenticating.
        val slots = Semaphore(32)
        while (!closed) {
            val tcp = try { server.accept() } catch (_: java.io.IOException) { if (closed) return else continue }
            if (!slots.tryAcquire()) { tcp.close(); continue }
            spawn {
                val accepted = try { runCatching { Conn.accept(host.identity, tcp) } } finally { slots.release() }
                accepted.getOrNull()?.let { (c, h) -> incoming(c, h) }
            }
        }
    }

    private fun incoming(c: Conn, h: Hello) {
        if (h.role == Role.PAIR) {
            try {
                pairListener(c, h.device)
                c.close()
            } catch (e: Exception) {
                c.refuse(LinkException(codeOf(e), e.message ?: "pairing failed"))
                emit(Event.PairingFailed(codeOf(e), e.message ?: "pairing failed"))
            }
            return
        }
        if (!isTrusted(c.peerId)) return c.refuse(LinkException("NOT_TRUSTED", "this device is not paired"))
        c.welcome(host.me(), h.role)
        if (h.role == Role.CONTROL) {
            held.remove(c.peerId)
            return runSession(Session(c.peerId, c, false), h.device)
        }
        val w = h.channel?.let { waiting.remove(it) }
        when {
            w == null -> serveChannel(c)
            w.peer == c.peerId -> { channels[c] = c.peerId; if (!w.f.complete(c)) c.close() }
            else -> c.refuse(LinkException("AUTH_FAILED", "wrong device"))
        }
    }

    /** The peer opened this channel; its first message says what for. */
    private fun serveChannel(c: Conn) {
        channels[c] = c.peerId
        try {
            c.timeout(60_000)
            when (val m = c.reader.msg()) {
                is Msg.TransferStart -> transfers.receive(m.id, c)
                is Msg.ProbeStart -> serveProbe(c)
                is Msg.MediaRead, is Msg.ThumbRead -> serveMedia(c, m)
                else -> c.refuse(LinkException("PROTOCOL", "unsupported channel purpose"))
            }
        } finally {
            channels.remove(c)
            c.close()
        }
    }

    private fun serveProbe(c: Conn) {
        var bytes = 0L
        var start = 0L
        while (true) when (val f = c.reader.next()) {
            is Frame.Data -> if (start == 0L) start = System.nanoTime() else bytes += f.length
            is Frame.Message -> {
                c.writer.msg(Msg.ProbeResult(bytes, if (start == 0L) 0 else (System.nanoTime() - start) / 1000))
                return
            }
        }
    }

    /** Serves reads until the player hangs up; one channel handles many requests. */
    private fun serveMedia(c: Conn, first: Msg) {
        var m: Msg = first
        val buf = ByteArray(256 shl 10)
        c.timeout(10 * 60_000)
        while (true) {
            try {
                when (m) {
                    is Msg.ThumbRead -> host.thumbnail(m.item)?.let { c.writer.data(it) }
                    is Msg.MediaRead -> {
                        var left = m.length
                        host.openMedia(m.item, m.offset).use { s ->
                            while (left > 0) {
                                val n = s.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                                if (n < 0) throw LinkException("MEDIA_UNAVAILABLE", "the file ended early")
                                c.writer.data(buf, n)
                                left -= n
                            }
                        }
                    }
                    else -> throw LinkException("PROTOCOL", "unexpected message")
                }
            } catch (e: Exception) {
                return c.refuse(LinkException(if (e is LinkException) e.code else "MEDIA_UNAVAILABLE", e.message ?: "cannot read this item"))
            }
            c.writer.msg(Msg.MediaEnd)
            m = c.reader.msg()
        }
    }

    // ---- sessions ----

    private fun admit(s: Session): Boolean = synchronized(sessions) {
        val initiator = { x: Session -> if (x.dialled) host.identity.id else x.peer }
        sessions.find { it.peer == s.peer && it.transport == s.transport }?.let { old ->
            // If both sides dialled at once, both keep the one opened by the smaller id.
            if (System.nanoTime() - old.opened < 3_000_000_000 && initiator(old) < initiator(s)) return false
            old.closing = true
            sessions.remove(old)
            old.conn.close()
        }
        sessions.add(s)
        true
    }

    private fun runSession(s: Session, device: DeviceInfo) {
        if (!admit(s)) return s.conn.close()
        host.seen(device, if (s.dialled && s.transport == Transport.NETWORK) "${s.conn.remote.address.hostAddress}:${s.conn.remote.port}" else null)
        s.conn.timeout(16_000)
        emit(Event.Devices)
        spawn {
            try {
                while (!s.closing || s.out.isNotEmpty()) {
                    s.conn.writer.msg(s.out.poll(5, TimeUnit.SECONDS) ?: Msg.Ping(System.nanoTime() / 1000))
                    if (s.closing && s.out.isEmpty()) break
                }
            } catch (_: Exception) {}
            s.conn.close()
        }
        s.out.offer(Msg.Ping(System.nanoTime() / 1000))
        s.out.offer(host.status())
        transfers.onConnected(s.peer)
        var clean = false
        try {
            while (true) when (val m = s.conn.reader.msg()) {
                is Msg.Ping -> s.out.offer(Msg.Pong(m.t))
                is Msg.Pong -> ((System.nanoTime() / 1000 - m.t) / 1000.0).let { ms -> s.rtt = s.rtt?.let { it * 0.7 + ms * 0.3 } ?: ms }
                is Msg.Unpair -> { clean = true; host.forget(s.peer); cut(s.peer); break }
                is Msg.Disconnect -> { clean = true; held.add(s.peer); break }
                else -> handle(s, m)
            }
        } catch (_: Exception) {}
        clean = clean || s.closing
        s.closing = true
        s.conn.close()
        sessions.remove(s)
        if (!clean) synchronized(stats) { stat(s.peer, s.transport).drops.addLast(System.nanoTime()) }
        // A link that merely broke may return in a moment; the mirror itself decides how long to wait.
        if (clean && !connected(s.peer)) host.screenStopped(s.peer)
        emit(Event.Devices)
    }

    /** Closes every data channel of a device whose trust ended. */
    private fun cut(peer: String) {
        channels.filterValues { it == peer }.keys.forEach { it.close() }
        transfers.stopAll(peer)
    }

    fun connected(peer: String) = sessions.any { it.peer == peer }

    private fun stat(peer: String, t: Transport) = stats.getOrPut(peer to t) { Stat() }
    private fun measured(peer: String, t: Transport) = synchronized(stats) { stat(peer, t).bps }
    internal fun recordSpeed(peer: String, t: Transport, bps: Double) = synchronized(stats) {
        stat(peer, t).run { this.bps = this.bps?.let { it * 0.5 + bps * 0.5 } ?: bps }
    }

    fun links(peer: String) = sessions.filter { it.peer == peer }.map {
        Link(it.transport, it.conn.remote.address.hostAddress ?: "", it.rtt, measured(peer, it.transport))
    }

    private fun session(peer: String): Session {
        val all = sessions.filter { it.peer == peer }
        val cands = synchronized(stats) {
            all.map { s ->
                val st = stat(s.peer, s.transport)
                while (st.drops.isNotEmpty() && System.nanoTime() - st.drops.first() > 300_000_000_000) st.drops.removeFirst()
                Selector.Candidate(s.transport, st.bps, s.rtt, st.drops.size)
            }
        }
        return Selector.best(cands)?.let { all[it] } ?: throw LinkException("UNREACHABLE", "device is not reachable")
    }

    /** With several links and no measurements, probes each before a big transfer. */
    internal fun sessionFor(peer: String, bytes: Long): Session {
        val all = sessions.filter { it.peer == peer }
        if (all.size > 1 && bytes > 64L shl 20) {
            for (s in all) if (measured(peer, s.transport) == null) runCatching { recordSpeed(peer, s.transport, probe(s)) }
        }
        return session(peer)
    }

    fun send(peer: String, m: Msg) = session(peer).send(m)
    private fun trySend(peer: String, m: Msg) { runCatching { send(peer, m) } }
    fun broadcastStatus() { val m = host.status(); sessions.map { it.peer }.distinct().forEach { trySend(it, m) } }

    private fun request(peer: String, make: (Long) -> Msg): Msg {
        val req = nextReq.getAndIncrement()
        val f = CompletableFuture<Msg>()
        requests[req] = peer to f
        try {
            send(peer, make(req))
            return f.get(20, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            throw LinkException("TIMEOUT", "the other device did not answer in time")
        } finally {
            requests.remove(req)
        }
    }

    /**
     * Opens a data channel over the same path as `s`. Whoever dialled the session
     * dials again, because only that direction is known to work.
     */
    internal fun openChannel(s: Session): Conn {
        val id = Pairing.randomHex(16)
        if (s.dialled) return dialChannel(s, id)
        val w = Waiter(s.peer)
        waiting[id] = w
        try {
            s.send(Msg.OpenChannel(id))
            return w.f.get(10, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            throw LinkException("TIMEOUT", "the other device did not open a connection")
        } finally {
            waiting.remove(id)
        }
    }

    private fun dialChannel(s: Session, id: String): Conn =
        Conn.dial(host.identity, host.me(), s.conn.remote, { it == s.peer }, Role.CHANNEL, id).first.also { channels[it] = s.peer }

    fun release(c: Conn) { channels.remove(c); c.close() }

    fun overUsb(peer: String) = sessions.any { it.peer == peer && it.transport == Transport.USB && !it.closing }

    /** Live pictures need a steady link more than a fast one, so a cable always wins over Wi-Fi. */
    fun openScreen(peer: String, info: Msg.ScreenStream): Conn {
        val s = sessions.firstOrNull { it.peer == peer && it.transport == Transport.USB } ?: session(peer)
        return openChannel(s).also { it.live(); it.writer.msg(info) }
    }

    private fun handle(s: Session, m: Msg) {
        val peer = s.peer
        when (m) {
            is Msg.OpenChannel -> if (s.dialled) spawn { serveChannel(dialChannel(s, m.channel)) }
            is Msg.TransferRequest -> transfers.onRequest(peer, m)
            is Msg.TransferAccept -> transfers.onAccepted(peer, m)
            is Msg.TransferReject -> transfers.onRejected(peer, m)
            is Msg.TransferPause -> transfers.onPause(peer, m.id)
            is Msg.TransferResume -> transfers.onResume(peer, m.id)
            is Msg.TransferCancel -> transfers.onCancel(peer, m.id)
            is Msg.ClipboardUpdate -> emit(Event.Clipboard(peer, m.text))
            is Msg.ClipboardImage -> Pictures.decode(m.data)?.let { emit(Event.Picture(peer, Pictures.type(it)!!, it)) }
            is Msg.Capture -> host.capture(peer, m)
            is Msg.HandHold -> emit(Event.Hand(peer, m.id, m.what))
            is Msg.HandNear -> emit(Event.HandNear(peer))
            is Msg.HandTake -> spawn {
                val h = inHand.get()?.takeIf { it.id == m.id && System.nanoTime() - it.at < Wire.HOLD_SECONDS * 1_000_000_000L && inHand.compareAndSet(it, null) }
                try {
                    if (h == null) throw LinkException("NOT_FOUND", "nothing is held there any more. Grab it again")
                    tellHand(Msg.HandHold(0), peer)
                    val source = h.source()
                    transfers.send(peer, listOf(source), m.req)
                    emit(Event.HandTaken(peer))
                } catch (e: Exception) { refuse(peer, m.req, e.message ?: "cannot read it") }
            }
            is Msg.PointerState -> emit(Event.Pointer(peer, m.state))
            is Msg.OpenLink -> if (Names.webLink(m.url)) emit(Event.OpenLink(peer, m.url))
            is Msg.Ring -> host.ring(peer, m.on)
            is Msg.NotificationAct -> host.noteAct(peer, m)
            is Msg.MediaControl -> host.mediaControl(peer, m)
            is Msg.FsList -> spawn {
                trySend(peer, try { Msg.FsEntries(m.req, host.listFiles(m.path)) } catch (e: Exception) { Msg.FsEntries(m.req, emptyList(), e.message ?: "cannot list this folder") })
            }
            is Msg.FsPull -> spawn {
                try { transfers.send(peer, host.resolveShared(m.paths), m.req) } catch (e: Exception) { trySend(peer, Msg.FsEntries(m.req, emptyList(), e.message ?: "cannot read this file")) }
            }
            is Msg.FsEntries -> if (pulls.remove(m.req) != null) {
                m.error?.let { emit(Event.Notice("PULL_FAILED", it)) }
            } else reply(peer, m.req, m)
            is Msg.MediaItems -> reply(peer, m.req, m)
            is Msg.MediaList -> spawn {
                trySend(peer, try {
                    val (items, total) = host.listMedia(m.kind, m.query, m.offset.coerceAtLeast(0), m.limit.coerceIn(1, 200))
                    Msg.MediaItems(m.req, items, total)
                } catch (e: Exception) { Msg.MediaItems(m.req, emptyList(), 0, e.message ?: "media is unavailable") })
            }
            is Msg.StartScreenStream -> host.screenRequested(peer, m)
            is Msg.StopScreenStream -> host.screenStopped(peer)
            is Msg.RemoteInput -> host.remoteInput(peer, m)
            else -> {}
        }
    }

    private fun reply(peer: String, req: Long, m: Msg) {
        // Only the device that was asked may answer.
        requests[req]?.takeIf { it.first == peer }?.second?.complete(m)
    }

    // ---- connecting ----

    fun nearbyUp(d: DeviceInfo, addrs: List<InetSocketAddress>) {
        if (d.id == host.identity.id || d.id.length != 64) return
        nearby[d.id] = d to addrs
        emit(Event.Devices)
        spawn { dialMissing() }
    }
    fun nearbyDown(id: String) { if (nearby.remove(id) != null) emit(Event.Devices) }
    /** Discovered but not paired. */
    fun strangers(): List<DeviceInfo> { val t = host.trusted().map { it.info.id }; return nearby.values.map { it.first }.filter { it.id !in t } }

    private fun dialMissing() {
        val trusted = host.trusted()
        for (d in trusted) {
            val id = d.info.id
            if (id in held || sessions.any { it.peer == id && it.transport == Transport.NETWORK } || !dialling.add(id)) continue
            spawn { try { dialKnown(d) } finally { dialling.remove(id) } }
        }
        if (usbPort != null && sessions.none { it.transport == Transport.USB } && dialling.add("usb")) {
            spawn { try { dialUsb(usbPort) } finally { dialling.remove("usb") } }
        }
    }

    /** Any paired computer may be at the other end of the cable; the certificate tells which. */
    private fun dialUsb(port: Int) {
        val addr = InetSocketAddress("127.0.0.1", port)
        var seen: String? = null
        try {
            val (c, d) = Conn.dial(host.identity, host.me(), addr, { seen = it; it !in held && isTrusted(it) }, Role.CONTROL)
            setStranger(null)
            spawn { runSession(Session(c.peerId, c, true), d) }
        } catch (e: LinkException) {
            val id = seen
            if (id != null && id !in held && (!isTrusted(id) || e.code == "NOT_TRUSTED")) {
                if (usbStranger?.id != id) runCatching {
                    val (c, d) = Conn.dial(host.identity, host.me(), addr, { it == id }, Role.PAIR)
                    c.close()
                    setStranger(d)
                }
            } else if (e.code == "UNREACHABLE") setStranger(null)
        }
    }

    private fun setStranger(d: DeviceInfo?) {
        if (usbStranger != d) { usbStranger = d; emit(Event.Devices) }
    }

    private fun parse(e: String) = InetSocketAddress(e.substringBeforeLast(':'), e.substringAfterLast(':').toInt())

    private fun dialKnown(d: Trusted) {
        val addrs = (nearby[d.info.id]?.second.orEmpty() + listOfNotNull(d.endpoint?.let(::parse))).distinct()
        var last: Exception = LinkException("UNREACHABLE", "device is not reachable")
        for (a in addrs) try { return connectTo(d.info.id, a) } catch (e: Exception) { last = e }
        throw last
    }

    fun connectTo(id: String, addr: InetSocketAddress) {
        val (c, d) = try {
            Conn.dial(host.identity, host.me(), addr, { it == id }, Role.CONTROL)
        } catch (e: LinkException) {
            if (e.code == "NOT_TRUSTED") {
                // The other side removed us; say so instead of retrying forever.
                host.forget(id)
                emit(Event.Devices)
                emit(Event.Notice("REVOKED", "A device removed this pairing. Pair again to reconnect."))
            }
            throw e
        }
        if (!isTrusted(id)) { c.close(); throw LinkException("NOT_TRUSTED", "this device is not paired") }
        spawn { runSession(Session(id, c, true), d) }
    }

    fun connect(id: String) {
        held.remove(id)
        val d = host.trusted().find { it.info.id == id } ?: throw LinkException("NOT_TRUSTED", "this device is not paired")
        usbPort?.let { if (dialling.add("usb")) try { dialUsb(it) } finally { dialling.remove("usb") } }
        try { dialKnown(d) } catch (e: Exception) { if (!connected(id)) throw e }
    }

    private fun finish(id: String, last: Msg) = sessions.filter { it.peer == id }.forEach { s ->
        s.out.offer(last)
        s.closing = true
    }

    fun disconnect(id: String) { held.add(id); finish(id, Msg.Disconnect) }

    /** Revokes trust and cuts every open connection to the device. */
    fun unpair(id: String) {
        host.forget(id)
        finish(id, Msg.Unpair)
        cut(id)
        emit(Event.Devices)
    }

    // ---- pairing ----

    /** Text for a QR code. Valid once, for two minutes; replaces any earlier one. */
    fun newQr(hosts: List<String> = host.addresses()): String {
        val secret = Pairing.randomHex(16)
        synchronized(this) { qr = secret to System.nanoTime() }
        return QrPayload(host.identity.id, secret, host.me().name, port, hosts).toUri()
    }
    fun cancelQr() = synchronized(this) { qr = null }

    private fun paired(d: DeviceInfo) {
        host.trust(d)
        held.remove(d.id)
        if (usbStranger?.id == d.id) usbStranger = null
        emit(Event.Paired(d))
        emit(Event.Devices)
    }

    private fun failed(m: String): LinkException {
        synchronized(pairFailures) { pairFailures.addLast(System.nanoTime()) }
        return LinkException("PAIRING_FAILED", m)
    }

    private fun pairListener(c: Conn, d: DeviceInfo) {
        synchronized(pairFailures) {
            while (pairFailures.isNotEmpty() && System.nanoTime() - pairFailures.first() > 60_000_000_000) pairFailures.removeFirst()
            if (pairFailures.size >= 5) throw LinkException("PAIRING_FAILED", "too many failed attempts; wait a minute")
        }
        c.welcome(host.me(), Role.PAIR)
        c.timeout(20_000)
        val me = host.identity.id
        val first = try { c.reader.msg() } catch (_: java.io.EOFException) { return } // Only asked for our name.
        when (first) {
            is Msg.PairQr -> {
                val secret = synchronized(this) {
                    qr?.takeIf { System.nanoTime() - it.second < Pairing.QR_LIFETIME_MS * 1_000_000 }?.first
                        ?.takeIf { Pairing.same(first.proof, Pairing.qrProof(it, "scanner", d.id, me)) }
                        // Taken on success, so a photographed code cannot be reused.
                        ?.also { qr = null }
                } ?: throw failed("the QR code is wrong or has expired")
                paired(d)
                c.writer.msg(Msg.PairQrOk(Pairing.qrProof(secret, "shower", d.id, me)))
                runCatching { c.reader.next() } // Let the peer read the reply before we close.
            }
            is Msg.PairCommit -> {
                val mine = Pairing.randomHex(32)
                c.writer.msg(Msg.PairNonce(mine))
                val theirs = (c.reader.msg() as? Msg.PairReveal ?: throw LinkException("PROTOCOL", "expected PAIR_REVEAL")).nonce
                if (!Pairing.same(first.commit, Pairing.commit(theirs))) throw failed("the other device sent inconsistent data")
                confirmCode(c, d, Pairing.sasCode(d.id, me, theirs, mine))
            }
            else -> throw LinkException("PROTOCOL", "unexpected pairing message")
        }
    }

    /** Shows the code and waits until both people have confirmed it. */
    private fun confirmCode(c: Conn, d: DeviceInfo, code: String) {
        val answer = CompletableFuture<Boolean>()
        if (!sas.compareAndSet(null, answer)) throw LinkException("PAIRING_FAILED", "another pairing is already in progress")
        try {
            c.timeout(90_000)
            emit(Event.PairingCode(d, code))
            // A rejection or disconnect on the other side ends our wait at once.
            val remote = CompletableFuture.supplyAsync({ (c.reader.msg() as? Msg.PairConfirm)?.accept == true }, pool)
            remote.whenComplete { ok, e -> if (e != null || ok != true) answer.complete(false) }
            val yes = try { answer.get(90, TimeUnit.SECONDS) } catch (_: TimeoutException) { throw LinkException("TIMEOUT", "nobody confirmed the code in time") }
            c.writer.msg(Msg.PairConfirm(yes))
            if (!yes) throw failed(if (remote.isDone) "the code was rejected on the other device" else "the code was rejected on this device")
            val theirs = try { remote.get(90, TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
            if (!theirs) throw failed("the code was rejected on the other device")
            paired(d)
        } finally {
            sas.set(null)
        }
    }

    /** The user's answer to [Event.PairingCode]. */
    fun answerCode(accept: Boolean) { sas.get()?.complete(accept) }

    /** Call only after the user approved [QrPayload.name]. */
    fun pairWithQr(q: QrPayload): DeviceInfo {
        val addrs = q.hosts.map { InetSocketAddress(it, q.port) } + listOfNotNull(usbPort?.let { InetSocketAddress("127.0.0.1", it) })
        var last: Exception = LinkException("UNREACHABLE", "device is not reachable")
        for (a in addrs) {
            try {
                val (c, d) = Conn.dial(host.identity, host.me(), a, { it == q.id }, Role.PAIR)
                c.use {
                    c.writer.msg(Msg.PairQr(Pairing.qrProof(q.secret, "scanner", host.identity.id, q.id)))
                    val ok = c.reader.msg() as? Msg.PairQrOk
                    if (ok == null || !Pairing.same(ok.proof, Pairing.qrProof(q.secret, "shower", host.identity.id, q.id))) {
                        throw LinkException("PAIRING_FAILED", "the other device could not prove its identity")
                    }
                }
                paired(d)
                connectTo(d.id, a)
                return d
            } catch (e: LinkException) {
                if (e.code == "PAIRING_FAILED") throw e
                last = e
            } catch (e: java.io.IOException) {
                last = e
            }
        }
        throw last
    }

    fun pairNearby(id: String): DeviceInfo {
        val addrs = if (usbStranger?.id == id) listOf(InetSocketAddress("127.0.0.1", usbPort!!)) else nearby[id]?.second.orEmpty()
        var last: Exception = LinkException("UNREACHABLE", "device is not reachable")
        for (a in addrs) try { return pairCodeAt(a) } catch (e: LinkException) { if (e.code != "UNREACHABLE") throw e; last = e }
        throw last
    }

    fun pairCodeAt(addr: InetSocketAddress): DeviceInfo {
        val (c, d) = Conn.dial(host.identity, host.me(), addr, { true }, Role.PAIR)
        c.use {
            val mine = Pairing.randomHex(32)
            c.writer.msg(Msg.PairCommit(Pairing.commit(mine)))
            val theirs = (c.reader.msg() as? Msg.PairNonce ?: throw LinkException("PROTOCOL", "expected PAIR_NONCE")).nonce
            c.writer.msg(Msg.PairReveal(mine))
            confirmCode(c, d, Pairing.sasCode(host.identity.id, d.id, mine, theirs))
        }
        // The listener may store its trust a moment after us.
        for (wait in longArrayOf(50, 300, 1000)) {
            Thread.sleep(wait)
            try {
                val (s, info) = Conn.dial(host.identity, host.me(), addr, { it == d.id }, Role.CONTROL)
                spawn { runSession(Session(d.id, s, true), info) }
                return d
            } catch (e: LinkException) { if (e.code != "NOT_TRUSTED") throw e }
        }
        throw LinkException("NOT_TRUSTED", "the other device did not finish pairing")
    }

    // ---- small features ----

    fun listFiles(peer: String, path: String): List<FsEntry> {
        val r = request(peer) { Msg.FsList(it, path) } as? Msg.FsEntries ?: throw LinkException("PROTOCOL", "unexpected reply")
        r.error?.let { throw LinkException("REMOTE_FILES", it) }
        return r.entries
    }

    fun pullFiles(peer: String, paths: List<String>) {
        val req = nextReq.getAndIncrement()
        pulls[req] = peer
        send(peer, Msg.FsPull(req, paths))
    }

    fun sendClipboard(peer: String, text: String) {
        if (text.length > 1 shl 20) throw LinkException("INTERNAL", "the clipboard text is too large (limit 1 MB)")
        send(peer, Msg.ClipboardUpdate(text))
    }

    /** [data] is a PNG or JPEG file. */
    fun sendPicture(peer: String, data: ByteArray) {
        val type = Pictures.type(data) ?: throw LinkException("INTERNAL", "This is not a picture.")
        if (data.size > Wire.MAX_PICTURE) throw LinkException("INTERNAL", "The picture is too large for the clipboard. Send it as a file.")
        send(peer, Msg.ClipboardImage(type, java.util.Base64.getEncoder().encodeToString(data)))
    }

    /** Holds [s] in the hand and tells every connected device. Returns how many were told. */
    fun grab(s: Source, what: String) = grab(what) { s }

    /** The same for something that is still being made. [source] may wait, and throws when there is nothing. */
    fun grab(what: String, source: () -> Source): Int {
        val h = Held(nextReq.getAndIncrement(), source, System.nanoTime())
        inHand.set(h)
        return tellHand(Msg.HandHold(h.id, what), null)
    }

    /** Nothing is held after all. */
    fun letGo() { if (inHand.getAndSet(null) != null) tellHand(Msg.HandHold(0), null) }

    /** Tells every connected device that a grab is likely, so that its camera is on in time. */
    fun handNear() { sessions.map { it.peer }.distinct().forEach { trySend(it, Msg.HandNear) } }

    private fun tellHand(m: Msg.HandHold, except: String?) =
        sessions.map { it.peer }.distinct().filter { it != except }.count { p -> runCatching { send(p, m) }.isSuccess }

    /** Asks for what [peer] holds. It arrives as a transfer with this number. */
    fun take(peer: String, id: Long): Long {
        val req = nextReq.getAndIncrement()
        pulls[req] = peer
        try { send(peer, Msg.HandTake(req, id)) } catch (e: Exception) { pulls.remove(req); throw e }
        return req
    }

    /** Tells the computer that the photo or file it asked for does not come. */
    fun refuse(peer: String, req: Long, why: String) = trySend(peer, Msg.FsEntries(req, emptyList(), why))

    fun openLink(peer: String, url: String) {
        if (!Names.webLink(url)) throw LinkException("INTERNAL", "This is not a web address.")
        send(peer, Msg.OpenLink(url))
    }

    /** Upload throughput in bytes per second over one link. */
    private fun probe(s: Session): Double {
        val c = openChannel(s)
        try {
            c.timeout(5000)
            c.writer.msg(Msg.ProbeStart)
            // Random bytes, so nothing on the path can compress them.
            val block = ByteArray(256 shl 10).also { java.util.Random().nextBytes(it) }
            val t = System.nanoTime()
            // At least five blocks: the first is not counted, and may be slow.
            var sent = 0
            while (sent < 5 || System.nanoTime() - t < 400_000_000) { c.writer.data(block); sent++ }
            c.writer.msg(Msg.ProbeEnd)
            val r = c.reader.msg() as? Msg.ProbeResult
            if (r == null || r.micros <= 0 || r.bytes <= 0) throw LinkException("PROTOCOL", "bad probe result")
            return r.bytes * 1e6 / r.micros
        } finally {
            release(c)
        }
    }

    fun measure(peer: String) {
        val all = sessions.filter { it.peer == peer }
        if (all.isEmpty()) throw LinkException("UNREACHABLE", "device is not reachable")
        all.forEach { recordSpeed(peer, it.transport, probe(it)) }
        emit(Event.Devices)
    }
}
