package com.mdlink.app

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withTimeoutOrNull
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.mdlink.app.hand.Hands
import com.mdlink.app.screen.InputService
import com.mdlink.app.screen.ScreenService
import com.mdlink.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

data class DeviceUi(val row: DeviceRow, val links: List<Link>) {
    val name get() = row.alias ?: row.name
    val connected get() = links.isNotEmpty()
}

data class ScreenAsk(val peer: String, val params: Msg.StartScreenStream)
data class Shared(val sources: List<Source>)
/** Text another app shared. `link` is the web address in it, if there is one. */
data class SharedText(val text: String, val link: String?)
/** `code` selects the advice shown under the message. */
data class Notice(val code: String, val message: String)

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val prefStore by lazy { PrefStore(this) }
    val prefs = MutableStateFlow(Prefs(Build.MODEL))
    lateinit var dao: LinkDao private set
    /** For callers that may run before the app has finished starting. */
    suspend fun readyDao(): LinkDao { while (!::dao.isInitialized) kotlinx.coroutines.delay(20); return dao }
    lateinit var files: Files private set

    val node = MutableStateFlow<Node?>(null)
    val devices = MutableStateFlow<List<DeviceUi>>(emptyList())
    val nearby = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val usbStranger = MutableStateFlow<DeviceInfo?>(null)
    val transfers = MutableStateFlow<List<TransferView>>(emptyList())
    val pairingCode = MutableStateFlow<Event.PairingCode?>(null)
    val screenAsk = MutableStateFlow<ScreenAsk?>(null)
    /** Peer currently watching this screen. */
    val screenPeer = MutableStateFlow<String?>(null)
    /** Files another app shared with us, waiting for a destination. */
    val shared = MutableStateFlow<Shared?>(null)
    val sharedText = MutableStateFlow<SharedText?>(null)
    /** The photo or scan being made. */
    val capture = MutableStateFlow<CaptureJob?>(null)
    /** Per computer: whether this phone may be its touchpad. */
    val pointer = MutableStateFlow<Map<String, String>>(emptyMap())
    /** In order and off the main thread, so a slow connection never holds up the screen. */
    private val pointerQueue = Channel<Pair<String, Msg.Pointer>>(Channel.UNLIMITED)
    fun point(peer: String, m: Msg.Pointer) { pointerQueue.trySend(peer to m) }
    private val noticeQueue = Channel<Notice>(16)
    val notices = noticeQueue.receiveAsFlow()
    @Volatile var visible = false

    override fun onCreate() {
        super.onCreate()
        self = this
        Notifications.createChannels(this)
        scope.launch { for ((peer, m) in pointerQueue) runCatching { node.value?.send(peer, m) } }
        scope.launch {
            dao = LinkDb.open(this@App).dao()
            files = Files(this@App) { prefs.value.folders }
            prefs.value = prefStore.flow.first()
            launch { prefStore.flow.collect { prefs.value = it } }
            try {
                val host = AndroidHost(this@App, KeystoreIdentity.load())
                // Before the node starts, so nothing being received can be mistaken for a leftover.
                runCatching { files.dropOrphans(host.loadTransfers().filter { !it.state.finished }.flatMap { it.sinks }.filterNotNull().toSet()) }
                val n = Node(host)
                node.value = n
                refresh()
                Discovery(this@App, n).run()
            } catch (e: Exception) {
                notice(codeOf(e), "The connection service could not start: ${e.message}")
            }
        }
    }

    fun notice(code: String, message: String) { noticeQueue.trySend(Notice(code, message)) }

    /** Runs a node operation off the main thread and reports failures to the user. */
    fun act(done: () -> Unit = {}, f: (Node) -> Unit) {
        scope.launch {
            // A tap in the first second waits for the engine instead of failing.
            val n = node.value ?: withTimeoutOrNull(10_000) { node.filterNotNull().first() } ?: return@launch notice("STARTING", "The app could not start its connection. Close it and open it again.")
            try { f(n); launch(Dispatchers.Main) { done() } } catch (e: Exception) { notice(codeOf(e), e.message ?: "Something went wrong.") }
        }
    }

    /** Puts the camera away. A computer that is still waiting is told. */
    fun endCapture(job: CaptureJob) {
        if (!job.answered && job.peer != null) { job.answered = true; scope.launch { node.value?.refuse(job.peer, job.req, "It was cancelled on the phone.") } }
        capture.compareAndSet(job, null)
    }

    fun refresh() {
        val n = node.value ?: return
        devices.value = dao.devices().map { DeviceUi(it, n.links(it.id)) }
        nearby.value = n.strangers()
        usbStranger.value = n.usbStranger
        transfers.value = n.transfers.list()
        LinkService.update(this)
        NoteService.active?.connected(devices.value.filter { it.connected }.map { it.row.id }.toSet())
    }

    fun updateDevice(id: String, f: (DeviceRow) -> DeviceRow) = scope.launch { dao.device(id)?.let { dao.put(f(it)) }; refresh() }

    companion object {
        lateinit var self: App private set
    }
}

class AndroidHost(private val app: App, override val identity: TlsIdentity) : Host {
    private val dao get() = app.dao

    override fun me() = DeviceInfo(identity.id, app.prefs.value.name, "phone", "Android ${Build.VERSION.RELEASE}")

    override fun addresses(): List<String> = NetworkInterface.getNetworkInterfaces().asSequence()
        // Mobile data and VPN addresses cannot be reached from the local network.
        .filter { it.isUp && !it.isLoopback && listOf("rmnet", "ccmni", "tun", "dummy", "pdp").none(it.name::startsWith) }
        .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.toList()

    override fun trusted() = dao.devices().map { Trusted(DeviceInfo(it.id, it.alias ?: it.name, it.kind, it.os), it.autoAccept, it.endpoint) }
    override fun trust(d: DeviceInfo) {
        val now = System.currentTimeMillis()
        val old = dao.device(d.id)
        dao.put(DeviceRow(d.id, d.name, d.kind, d.os, old?.alias, now, now, old?.autoAccept ?: false, old?.endpoint))
    }
    override fun forget(id: String) = dao.forget(id)
    override fun seen(d: DeviceInfo, endpoint: String?) {
        dao.device(d.id)?.let { dao.put(it.copy(name = d.name, os = d.os, lastSeen = System.currentTimeMillis(), endpoint = endpoint ?: it.endpoint)) }
    }

    override fun loadTransfers() = dao.transfers().mapNotNull { runCatching { Wire.json.decodeFromString(TransferRecord.serializer(), it.data) }.getOrNull() }
    override fun saveTransfer(t: TransferRecord) = dao.put(TransferRow(t.id, t.created, Wire.json.encodeToString(TransferRecord.serializer(), t)))

    override fun open(s: Source, offset: Long) = app.files.open(s.ref, offset)
    override fun createSink(name: String, size: Long) = app.files.createSink(name)
    override fun reopenSink(ref: String) = app.files.reopenSink(ref)
    override fun freeBytes() = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

    override fun listFiles(path: String) = app.files.list(path)
    override fun resolveShared(paths: List<String>) = app.files.resolve(paths)
    override fun listMedia(kind: String, query: String, offset: Int, limit: Int) = app.files.media(kind, query, offset, limit)
    override fun openMedia(id: String, offset: Long) = app.files.openMedia(id, offset).also { FastWifi.media() }
    override fun thumbnail(id: String) = app.files.thumbnail(id)

    override fun status(): Msg.DeviceStatus {
        val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return Msg.DeviceStatus(
            b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }?.let { it * 100 / scale },
            b?.let { it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 }, freeBytes(), InputService.active != null,
        )
    }

    override fun screenRequested(peer: String, m: Msg.StartScreenStream) {
        if (app.screenPeer.value == peer) return ScreenService.reconfigure(m)
        runCatching { app.node.value?.send(peer, Msg.ScreenState("requesting")) }
        app.screenAsk.value = ScreenAsk(peer, m)
        // Android does not let a background app open the consent dialog, so ask through a notification.
        if (!app.visible) Notifications.screenRequest(app, app.dao.device(peer)?.let { it.alias ?: it.name } ?: "Your computer")
    }
    override fun screenStopped(peer: String) {
        if (app.screenPeer.value == peer) ScreenService.stop(app)
        if (app.screenAsk.value?.peer == peer) { app.screenAsk.value = null; Notifications.cancelScreenRequest(app) }
    }
    override fun remoteInput(peer: String, m: Msg.RemoteInput) {
        // Only the computer that is watching may touch the screen.
        if (app.screenPeer.value != peer) return
        if (m.action == "keyframe") ScreenService.keyframe() else InputService.active?.perform(m)
    }

    override fun ring(peer: String, on: Boolean) = if (on) Ringer.start(app, peer) else Ringer.stop(app)

    override fun noteAct(peer: String, m: Msg.NotificationAct) { NoteService.active?.act(m) }
    override fun mediaControl(peer: String, m: Msg.MediaControl) { NoteService.active?.control(m) }

    override fun capture(peer: String, m: Msg.Capture) {
        val job = CaptureJob(if (m.kind == "scan") "scan" else "photo", peer, m.req)
        app.capture.value?.let { if (it.peer != null) app.endCapture(it) }
        app.capture.value = job
        // As with mirroring, Android lets the user, not us, bring a background app forward.
        if (!app.visible) Notifications.capture(app, app.dao.device(peer)?.let { it.alias ?: it.name } ?: "Your computer", job.scan)
    }

    override fun onEvent(e: Event) {
        when (e) {
            is Event.Devices -> app.refresh()
            is Event.Transfer -> {
                app.transfers.value = app.node.value?.transfers?.list().orEmpty()
                if (e.t.state == State.INCOMING && !app.visible) Notifications.incoming(app, e.t) else if (e.t.state != State.INCOMING) Notifications.cancel(app, e.t.id)
                LinkService.update(app)
                Hands.onTransfer(e.t)
            }
            is Event.PairingCode -> { app.pairingCode.value = e; if (!app.visible) Notifications.pairing(app, e.device.name) }
            is Event.Paired -> { app.pairingCode.value = null; app.notice("PAIRED", "Paired with ${e.device.name}.") }
            is Event.PairingFailed -> { app.pairingCode.value = null; app.notice(e.code, e.message) }
            is Event.Clipboard -> if (app.prefs.value.acceptClipboard) {
                app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From computer", e.text))
                app.notice("CLIPBOARD", "Copied text from ${app.dao.device(e.from)?.let { it.alias ?: it.name } ?: "your computer"}.")
            }
            is Event.Picture -> if (app.prefs.value.acceptClipboard && ClipPictures.put(app, e.data, e.mime))
                app.notice("CLIPBOARD", "Copied a picture from ${app.dao.device(e.from)?.let { it.alias ?: it.name } ?: "your computer"}.")
            is Event.Pointer -> app.pointer.value += e.from to e.state
            is Event.OpenLink ->
                // Android lets an app open another one only while it is on screen, so otherwise the user taps.
                if (app.visible) openLink(app, e.url)
                else Notifications.link(app, app.dao.device(e.from)?.let { it.alias ?: it.name } ?: "your computer", e.url)
            is Event.Hand -> Hands.onHold(e)
            is Event.HandNear -> Hands.onNear()
            is Event.HandTaken -> Hands.onTaken(e.by)
            is Event.Notice -> if (e.code != "PULL_FAILED" || !Hands.failed(e.message)) app.notice(e.code, e.message)
        }
    }
}

fun linkIntent(url: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
fun openLink(c: Context, url: String) { runCatching { c.startActivity(linkIntent(url)) }.onFailure { App.self.notice("NO_APP", "No installed app can open this link.") } }

/** Opens a received or sent file in whichever app handles it. */
fun openRef(c: Context, ref: String) {
    val uri = Uri.parse(ref)
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, c.contentResolver.getType(uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { c.startActivity(i) }.onFailure { App.self.notice("NO_APP", "No installed app can open this file.") }
}
