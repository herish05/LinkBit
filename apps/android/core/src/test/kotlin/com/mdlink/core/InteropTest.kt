package com.mdlink.core

import kotlinx.serialization.json.*
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.*

/** The Kotlin node against the real `mdlink` Rust binary, over real sockets. */
class InteropTest {
    private val dir: File = Files.createTempDirectory("mdlink").toFile()
    private val closers = ArrayList<() -> Unit>()

    @AfterTest fun clean() { closers.asReversed().forEach { runCatching(it) }; dir.deleteRecursively() }

    private fun until(what: String, ms: Long = 20_000, f: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (f()) return; Thread.sleep(10) }
        fail("timed out waiting for: $what")
    }

    private inner class Desktop(val home: File, port: Int = 0) {
        private val p = ProcessBuilder(
            File(System.getProperty("repo"), "target/debug/mdlink").path, "--dir", "$home/data", "--downloads", "$home/dl",
            "--port", "$port", "--name", "Rust desktop", "--pointer", "--no-usb", "--no-discovery",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val lines = CopyOnWriteArrayList<JsonObject>()
        val dl = File(home, "dl")

        init {
            Thread { p.inputStream.bufferedReader().forEachLine { lines += Wire.json.parseToJsonElement(it).jsonObject } }.apply { isDaemon = true }.start()
            closers += { p.destroyForcibly() }
            until("desktop starts") { lines.any { "ready" in it } }
        }
        private val ready = lines.first { "ready" in it }
        val port = ready["port"]!!.jsonPrimitive.int
        val id = ready["id"]!!.jsonPrimitive.content
        val addr = InetSocketAddress("127.0.0.1", this.port)

        fun kill() { p.destroyForcibly().waitFor() }
        fun tell(c: String) { p.outputStream.run { write("$c\n".encodeToByteArray()); flush() } }
        fun ask(c: String): JsonElement {
            val from = lines.size
            tell(c)
            var r: JsonObject? = null
            until("answer to '$c'") { r = lines.drop(from).find { it["command"]?.jsonPrimitive?.content == c }; r != null }
            r!!["error"]?.let { fail("$c: $it") }
            return r!!["ok"]!!
        }
        fun event(kind: String): JsonObject {
            until("desktop event $kind") { lines.any { it["event"]?.jsonPrimitive?.content == kind } }
            return lines.last { it["event"]?.jsonPrimitive?.content == kind }
        }
        fun qr() = QrPayload.parse(ask("qr").jsonObject["uri"]!!.jsonPrimitive.content).copy(hosts = listOf("127.0.0.1"))
        fun states() = ask("transfers").jsonArray.associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["state"]!!.jsonPrimitive.content }
    }

    private class FileSink(val f: File, val dl: File) : Sink {
        // "target path|partial file"
        override val ref get() = "${target}|${f.path}"
        var target = ""
        override fun length() = f.length()
        override fun read() = f.inputStream()
        override fun append(offset: Long): java.io.OutputStream {
            RandomAccessFile(f, "rw").use { it.setLength(offset) }
            return java.io.FileOutputStream(f, true)
        }
        override fun commit(): String { val t = File(dl, target); t.parentFile.mkdirs(); check(f.renameTo(t)); return t.path }
        override fun discard() { f.delete() }
    }

    private inner class Phone(home: File) : Host {
        override val identity = identity(home)
        val dl = File(home, "dl").apply { mkdirs() }
        val media = File(home, "media").apply { mkdirs() }
        val events = CopyOnWriteArrayList<Event>()
        val devices = CopyOnWriteArrayList<Trusted>()
        val saved = java.util.concurrent.ConcurrentHashMap<String, TransferRecord>()
        val node = Node(this, 0, null)
        init { closers += { node.close() } }

        override fun me() = DeviceInfo(identity.id, "Kotlin phone", "phone", "JVM")
        override fun addresses() = listOf("127.0.0.1")
        override fun trusted() = devices.toList()
        override fun trust(d: DeviceInfo) { devices.removeIf { it.info.id == d.id }; devices += Trusted(d, false, null) }
        override fun forget(id: String) { devices.removeIf { it.info.id == id } }
        override fun seen(d: DeviceInfo, endpoint: String?) {}
        override fun loadTransfers() = saved?.values?.toList() ?: emptyList()
        override fun saveTransfer(t: TransferRecord) { saved[t.id] = t }
        override fun open(s: Source, offset: Long) = File(s.ref).inputStream().apply { skipNBytes(offset) }
        @Volatile var broken: java.io.IOException? = null
        @Volatile var created = 0
        override fun createSink(name: String, size: Long): Sink { created++; broken?.let { throw it }; return newSink(name) }
        private fun newSink(name: String) = FileSink(File.createTempFile("part", null, dl), dl).apply { target = name }
        override fun reopenSink(ref: String) = File(ref.substringAfter('|')).takeIf { it.exists() }?.let { FileSink(it, dl).apply { target = ref.substringBefore('|') } }
        override fun freeBytes() = dl.usableSpace
        override fun listFiles(path: String) = (if (path.isEmpty()) media else File(media, path)).listFiles()!!.map { FsEntry(it.name, it.relativeTo(media).path, it.isDirectory, it.length()) }
        override fun resolveShared(paths: List<String>) = paths.map { File(media, it).let { f -> Source(f.path, f.name, f.length()) } }
        override fun listMedia(kind: String, query: String, offset: Int, limit: Int) =
            media.listFiles()!!.map { MediaItem(it.name, it.name, "video/mp4", it.length()) }.let { it to it.size }
        override fun openMedia(id: String, offset: Long) = File(media, id).inputStream().apply { skipNBytes(offset) }
        override fun thumbnail(id: String) = byteArrayOf(1, 2, 3)
        override fun status() = Msg.DeviceStatus(77, true, freeBytes(), false)
        override fun screenRequested(peer: String, m: Msg.StartScreenStream) {
            node.spawn {
                val c = node.openScreen(peer, Msg.ScreenStream(720, 1600, "h264", false))
                c.writer.data(byteArrayOf(0, 1) + ByteArray(8) + "frame".encodeToByteArray()); c.writer.flush()
                Thread.sleep(3000)
                c.writer.data(byteArrayOf(0, 1) + ByteArray(8) + "later".encodeToByteArray()); c.writer.flush()
                Thread.sleep(500)
                // Moving to another link: a second channel carries the same picture on.
                node.release(c)
                Thread.sleep(500)
                val k = node.openScreen(peer, Msg.ScreenStream(1600, 720, "h264", false))
                k.writer.data(byteArrayOf(0, 1) + ByteArray(8) + "moved".encodeToByteArray()); k.writer.flush()
                Thread.sleep(500)
                node.send(peer, Msg.ScreenState("stopped"))
                Thread.sleep(200)
                node.release(k)
            }
        }
        override fun screenStopped(peer: String) {}
        override fun remoteInput(peer: String, m: Msg.RemoteInput) {}
        override fun ring(peer: String, on: Boolean) = node.send(peer, Msg.Ring(on))
        val acts = java.util.concurrent.CopyOnWriteArrayList<Msg>()
        override fun noteAct(peer: String, m: Msg.NotificationAct) { acts += m }
        override fun mediaControl(peer: String, m: Msg.MediaControl) { acts += m }
        override fun capture(peer: String, m: Msg.Capture) {
            if (m.kind == "scan") node.refuse(peer, m.req, "cancelled on the phone")
            else node.spawn { node.transfers.send(peer, listOf(File(media, "a.txt").let { Source(it.path, "Photo.jpg", it.length()) }), m.req) }
        }
        override fun onEvent(e: Event) { events?.add(e) }
        fun state(id: String) = node.transfers.list().find { it.id == id }?.state
    }

    /** The JDK has no public API for self-signed certificates, so ask keytool. */
    private fun identity(home: File): TlsIdentity {
        val ks = File(home.apply { mkdirs() }, "id.p12")
        if (!ks.exists()) {
            val r = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "me", "-keyalg", "EC",
                "-groupname", "secp256r1", "-dname", "CN=mdlink", "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "testing", "-validity", "9999").start()
            assertEquals(0, r.waitFor())
        }
        val s = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "testing".toCharArray()) } }
        return TlsIdentity(s.getCertificate("me") as X509Certificate, s.getKey("me", "testing".toCharArray()) as java.security.PrivateKey)
    }

    private fun setup(): Pair<Phone, Desktop> {
        val d = Desktop(File(dir, "desk")); val p = Phone(File(dir, "phone"))
        p.node.pairWithQr(d.qr())
        until("connected") { p.node.connected(d.id) && d.ask("status").jsonObject["devices"]!!.jsonArray[0].jsonObject["links"]!!.jsonArray.isNotEmpty() }
        return p to d
    }

    private fun file(name: String, size: Int) = File(dir, name).apply { parentFile.mkdirs(); writeBytes(Random(size).nextBytes(size)) }
    private fun src(f: File, name: String = f.name) = Source(f.path, name, f.length())

    @Test fun qrPairingAndRevocation() {
        val d = Desktop(File(dir, "desk")); val p = Phone(File(dir, "phone"))
        val q = d.qr()
        assertEquals("PAIRING_FAILED", assertFailsWith<LinkException> { p.node.pairWithQr(q.copy(secret = "0".repeat(32))) }.code)
        assertFailsWith<Exception> { p.node.pairWithQr(q.copy(id = "0".repeat(64))) }
        assertTrue(p.devices.isEmpty())
        p.node.pairWithQr(q)
        until("status reaches desktop") {
            d.ask("status").jsonObject["devices"]!!.jsonArray.firstOrNull()?.jsonObject?.get("status")?.let { it as? JsonObject }?.get("battery")?.jsonPrimitive?.int == 77
        }
        d.ask("unpair *")
        until("phone forgets") { p.devices.isEmpty() && !p.node.connected(d.id) }
        assertFailsWith<LinkException> { p.node.connectTo(d.id, d.addr) }
    }

    @Test fun phoneShowsQr() {
        val d = Desktop(File(dir, "desk")); val p = Phone(File(dir, "phone"))
        d.ask("pair ${p.node.newQr()}")
        until("connected") { p.node.connected(d.id) }
    }

    @Test fun codePairingEitherWay() {
        for (phoneDials in listOf(true, false)) {
            val d = Desktop(File(dir, "desk$phoneDials")); val p = Phone(File(dir, "phone$phoneDials"))
            if (phoneDials) p.node.spawn { p.node.pairCodeAt(d.addr) } else d.tell("pair-code 127.0.0.1:${p.node.port}")
            val theirs = d.event("pairing_code")["code"]!!.jsonPrimitive.content
            until("phone code") { p.events.any { it is Event.PairingCode } }
            assertEquals(theirs, p.events.filterIsInstance<Event.PairingCode>().single().code)
            p.node.answerCode(true)
            Thread.sleep(150)
            assertTrue(p.devices.isEmpty(), "one confirmation must not be enough")
            d.tell("yes")
            until("connected") { p.node.connected(d.id) }
        }
    }

    @Test fun storageProblemsStopWithAReason() {
        val (p, d) = setup()
        val f = file("a.pdf", 35_000)
        p.broken = java.io.FileNotFoundException("open failed: ENOENT")
        val id = d.ask("send * ${f.path}").jsonObject["id"]!!.jsonPrimitive.content
        until("phone asks") { p.state(id) == State.INCOMING }
        p.node.transfers.answer(id, true)
        until("both sides give up") { d.states()[id] == "failed" && p.state(id) == State.FAILED }
        assertEquals(1, p.created)
        // Misreported as a network fault, it must still end after a few tries.
        p.broken = LinkException("CONNECTION_LOST", "flaky"); p.created = 0
        val again = d.ask("send * ${f.path}").jsonObject["id"]!!.jsonPrimitive.content
        until("phone asks") { p.state(again) == State.INCOMING }
        p.node.transfers.answer(again, true)
        val seen = LinkedHashSet<String>()
        runCatching { until("gives up") { seen += "${d.states()[again]}/${p.state(again)}/${p.created}"; d.states()[again] == "failed" } }.onFailure { fail("states seen: $seen") }
        assertTrue(p.created in 2..7, "tries: ${p.created}")
    }

    @Test fun filesBothWays() {
        val (p, d) = setup()
        val big = file("big.bin", 12_345_678); val empty = file("empty", 0)
        val id = p.node.transfers.send(d.id, listOf(src(big, "Trip/big.bin"), src(empty, "Trip/día/empty")))
        until("desktop asks") { d.states()[id] == "incoming" }
        assertFalse(File(d.dl, "Trip").exists())
        d.ask("accept $id")
        until("sent") { p.state(id) == State.DONE && d.states()[id] == "done" }
        assertContentEquals(big.readBytes(), File(d.dl, "Trip/big.bin").readBytes())
        assertEquals(0, File(d.dl, "Trip/día/empty").length())

        val back = d.ask("send * ${big.path}").jsonObject["id"]!!.jsonPrimitive.content
        until("phone asks") { p.state(back) == State.INCOMING }
        p.node.transfers.answer(back, true)
        until("received") { p.state(back) == State.DONE && d.states()[back] == "done" }
        assertContentEquals(big.readBytes(), File(p.dl, "big.bin").readBytes())

        val no = d.ask("send * ${big.path}").jsonObject["id"]!!.jsonPrimitive.content
        until("phone asks") { p.state(no) == State.INCOMING }
        p.node.transfers.answer(no, false)
        until("declined") { d.states()[no] == "rejected" }
    }

    @Test fun pauseAndResumeBothDirections() {
        val (p, d) = setup()
        d.ask("auto * on")
        p.devices.replaceAll { it.copy(autoAccept = true) }
        val big = file("big.bin", 120 shl 20)
        fun progress(id: String) = p.node.transfers.list().find { it.id == id }?.takeIf { it.state == State.ACTIVE }?.done ?: 0
        for (sending in listOf(true, false)) {
            val id = if (sending) p.node.transfers.send(d.id, listOf(src(big))) else d.ask("send * ${big.path}").jsonObject["id"]!!.jsonPrimitive.content
            until("progress") { progress(id) > 0 }
            p.node.transfers.pause(id)
            until("desktop paused") { d.states()[id] == "paused" }
            assertTrue(p.node.transfers.list().first { it.id == id }.done < big.length())
            d.ask("resume $id")
            until("resumed and finished") { p.state(id) == State.DONE && d.states()[id] == "done" }
            assertContentEquals(big.readBytes(), File(if (sending) d.dl else p.dl, "big.bin").readBytes())
        }
    }

    @Test fun survivesDesktopCrash() {
        var (p, d) = setup()
        d.ask("auto * on")
        val big = file("big.bin", 150 shl 20)
        val id = p.node.transfers.send(d.id, listOf(src(big)))
        until("progress") { p.node.transfers.list()[0].done > 8 shl 20 }
        d.kill() // SIGKILL: no chance to clean up.
        until("interrupted") { p.state(id) == State.INTERRUPTED }
        d = Desktop(d.home, d.port)
        p.node.connectTo(d.id, d.addr)
        until("finished") { p.state(id) == State.DONE && d.states()[id] == "done" }
        assertContentEquals(big.readBytes(), File(d.dl, "big.bin").readBytes())
    }

    @Test fun filesForAnAbsentComputerGoLater() {
        var (p, d) = setup()
        d.ask("auto * on"); d.kill()
        until("phone notices") { !p.node.connected(d.id) }
        val f = file("later.bin", 5000)
        val id = p.node.transfers.send(d.id, listOf(src(f)))
        assertEquals(State.WAITING, p.state(id))
        d = Desktop(d.home, d.port)
        p.node.connectTo(d.id, d.addr)
        until("delivered") { p.state(id) == State.DONE }
        assertContentEquals(f.readBytes(), File(d.dl, "later.bin").readBytes())
    }

    @Test fun mediaRangesThroughTheDesktopServer() {
        val (p, d) = setup()
        val bytes = Random(1).nextBytes(3_000_000)
        File(p.media, "Lake 1.mp4").writeBytes(bytes)
        val item = d.ask("media *").jsonObject["items"]!!.jsonArray[0].jsonObject
        val url = item["url"]!!.jsonPrimitive.content
        fun get(u: String, range: String?): Pair<Int, ByteArray> = (URI(u).toURL().openConnection() as HttpURLConnection).run {
            range?.let { setRequestProperty("Range", it) }
            responseCode to (if (responseCode < 400) inputStream.readBytes() else ByteArray(0))
        }
        assertContentEquals(bytes, get(url, null).second)
        get(url, "bytes=2999990-").let { (c, b) -> assertEquals(206, c); assertContentEquals(bytes.copyOfRange(2_999_990, 3_000_000), b) }
        get(url, "bytes=1000-1999").let { (c, b) -> assertEquals(206, c); assertContentEquals(bytes.copyOfRange(1000, 2000), b) }
        assertEquals(416, get(url, "bytes=3000000-").first)
        assertContentEquals(byteArrayOf(1, 2, 3), get(item["thumb"]!!.jsonPrimitive.content, null).second)
        assertEquals(404, get(url.replace(Regex("/[0-9a-f]{32}/"), "/${"0".repeat(32)}/"), null).first)
        // A player that seeks hangs up mid-stream; the next request must still work.
        repeat(5) { (URI(url).toURL().openConnection() as HttpURLConnection).run { inputStream.read(); disconnect() } }
        assertContentEquals(bytes, get(url, null).second)
    }

    @Test fun browseClipboardMeasureAndScreen() {
        val (p, d) = setup()
        File(p.media, "a.txt").writeText("hello"); File(d.dl, "b.txt").writeText("world")
        assertEquals("a.txt", d.ask("ls *").jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        d.ask("pull * a.txt")
        until("pulled by desktop") { File(d.dl, "a.txt").exists() }
        val root = p.node.listFiles(d.id, "").single()
        val b = p.node.listFiles(d.id, root.path).first { it.name == "b.txt" }
        p.node.pullFiles(d.id, listOf(b.path))
        until("pulled by phone") { File(p.dl, "b.txt").takeIf { it.exists() }?.readText() == "world" }
        assertFailsWith<LinkException> { p.node.listFiles(d.id, "0/../..") }

        p.node.sendClipboard(d.id, "héllo ✓")
        assertEquals("héllo ✓", d.event("clipboard")["text"]!!.jsonPrimitive.content)
        d.ask("clip * back")
        until("clipboard") { Event.Clipboard(d.id, "back") in p.events }

        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 5)
        p.node.sendPicture(d.id, png); d.event("picture")
        assertFailsWith<LinkException> { p.node.sendPicture(d.id, "text".encodeToByteArray()) }
        d.ask("picture * ${File(dir, "c.png").apply { writeBytes(png) }.path}")
        until("picture") { p.events.filterIsInstance<Event.Picture>().any { it.mime == "image/png" && it.data.contentEquals(png) } }

        // What the computer asked for needs no second yes; a refusal is told.
        d.ask("capture * photo")
        until("photo arrives") { File(d.dl, "Photo.jpg").exists() }
        d.ask("capture * scan")
        assertEquals("cancelled on the phone", d.event("notice")["message"]!!.jsonPrimitive.content)

        // Grabbed on one side, dropped on the other, in both directions and only once.
        assertEquals(1, p.node.grab(src(file("Screen.jpg", 5000)), "picture"))
        val held = d.event("hand_hold")["id"]!!.jsonPrimitive.content
        d.ask("take * $held")
        until("dropped on the computer") { File(d.dl, "Screen.jpg").let { it.exists() && it.length() == 5000L } }
        d.ask("take * $held")
        d.event("notice")
        // Told before the picture is ready: the computer may ask at once, and gets it as soon as it is there.
        p.node.handNear(); d.event("hand_near")
        val late = java.util.concurrent.CompletableFuture<Source>()
        val before = d.lines.count { it["event"]?.jsonPrimitive?.content == "hand_hold" }
        assertEquals(1, p.node.grab("picture") { late.get() })
        until("told early") { d.lines.count { it["event"]?.jsonPrimitive?.content == "hand_hold" } > before }
        d.ask("take * ${d.lines.last { it["event"]?.jsonPrimitive?.content == "hand_hold" }["id"]!!.jsonPrimitive.content}")
        Thread.sleep(300)
        late.complete(src(file("Late.jpg", 6000)))
        until("the late picture") { File(d.dl, "Late.jpg").let { it.exists() && it.length() == 6000L } }
        // When there is no picture after all, nothing stays held.
        p.node.grab("picture") { error("none") }; p.node.letGo()
        until("let go") { d.lines.last { it["event"]?.jsonPrimitive?.content == "hand_hold" }["id"]!!.jsonPrimitive.content == "0" }
        d.ask("grab ${file("Desk.png", 7000).path}")
        until("the phone is told") { p.events.any { it is Event.Hand && it.id > 0 && it.what == "picture" } }
        val req = p.node.take(d.id, p.events.filterIsInstance<Event.Hand>().last { it.id > 0 }.id)
        until("dropped on the phone") { File(p.dl, "Desk.png").let { it.exists() && it.length() == 7000L } }
        until("answers the request") { p.node.transfers.list().any { it.pull == req && it.state == State.DONE } }

        p.node.send(d.id, Msg.Pointer("click")) // Not allowed yet, so it must do nothing.
        p.node.send(d.id, Msg.Pointer("start")); d.event("pointer_ask")
        until("asking") { Event.Pointer(d.id, "asking") in p.events }
        d.ask("allow * on")
        until("allowed") { Event.Pointer(d.id, "allowed") in p.events }
        p.node.send(d.id, Msg.Pointer("move", 3f, -4.5f))
        d.event("pointer").let { assertEquals("move", it["action"]!!.jsonPrimitive.content); assertEquals(-4.5, it["dy"]!!.jsonPrimitive.double) }
        assertEquals(1, d.lines.count { it["event"]?.jsonPrimitive?.content == "pointer" })

        p.node.openLink(d.id, "https://example.org/a?b=1")
        assertEquals("https://example.org/a?b=1", d.event("open_link")["url"]!!.jsonPrimitive.content)
        assertFailsWith<LinkException> { p.node.openLink(d.id, "file:///etc/passwd") }
        // A peer that skips its own check is stopped by the receiver; the ring answer proves the bad link was read first.
        p.node.send(d.id, Msg.OpenLink("file:///etc/passwd"))
        d.ask("ring * on")
        assertEquals("true", d.event("ring")["on"]!!.jsonPrimitive.content)
        assertEquals(1, d.lines.count { it["event"]?.jsonPrimitive?.content == "open_link" })
        d.ask("link * http://example.org/")
        until("link") { Event.OpenLink(d.id, "http://example.org/") in p.events }

        fun note(id: String, title: String) = Msg.Notification(Note(id, "Chat ✓", "a.b", title, "Hello", 1, "aGk=", listOf(NoteAction("Reply", true))))
        p.node.send(d.id, note("old", "Old")); p.node.send(d.id, Msg.NotificationGone(""))
        p.node.send(d.id, note("1", "Asha")); p.node.send(d.id, note("1", "Asha again"))
        until("notification") { d.lines.any { "Asha again" in it.toString() } }
        d.ask("reply * On my way ✓")
        until("reply") { Msg.NotificationAct("1", 0, "On my way ✓") in p.acts } // Not "old": that list was cleared.
        p.node.send(d.id, Msg.Playing(NowPlaying("Music", "T", "A", true, 5, 10)))
        assertEquals("T", d.event("now_playing")["media"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        d.ask("play * pause")
        until("media control") { Msg.MediaControl("pause") in p.acts }

        p.node.measure(d.id)
        val up = p.node.links(d.id).single().bps!!
        val down = d.ask("measure *").jsonArray[0].jsonObject["links"]!!.jsonArray[0].jsonObject["bps"]!!.jsonPrimitive.double
        println("measured MB/s: phone to desktop ${up / 1e6}, desktop to phone ${down / 1e6}")
        assertTrue(up > 0 && down > 0, "$up $down") // Speed itself depends on the machine.

        val url = d.ask("mirror *").jsonObject["url"]!!.jsonPrimitive.content
        until("live") { d.lines.any { it["event"]?.jsonPrimitive?.content == "screen" && it["state"]?.jsonPrimitive?.content == "live" } }
        val s = java.io.DataInputStream(URI(url).toURL().openStream())
        fun packet() = ByteArray(s.readInt()).also(s::readFully)
        assertEquals(1600, Wire.json.parseToJsonElement(packet().decodeToString()).jsonObject["height"]!!.jsonPrimitive.int)
        var last = packet().decodeToString()
        assertTrue(last.endsWith("later") || last.endsWith("frame"), last)
        while (!last.endsWith("moved")) last = packet().decodeToString() // The same viewer sees the new channel.
        val t = System.nanoTime()
        assertFailsWith<java.io.EOFException> { packet() }
        assertTrue(System.nanoTime() - t < 3_000_000_000, "a real stop must not wait for a reconnect")
    }
}
