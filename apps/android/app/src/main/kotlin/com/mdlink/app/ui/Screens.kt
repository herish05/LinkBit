package com.mdlink.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mdlink.app.*
import com.mdlink.app.R
import com.mdlink.app.screen.InputService
import com.mdlink.core.*

@Composable
fun Page(content: LazyListScope.() -> Unit) = LazyColumn(
    Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
)

@Composable
fun BackTitle(text: String, back: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    IconAction(Icons.ChevronLeft, "Back", C.text, back)
    Title(text)
}

@Composable
private fun LinkLine(d: DeviceUi) {
    if (!d.connected) return Status("Not connected", C.muted, Icons.WifiOff)
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for (l in d.links) {
            val usb = l.transport == Transport.USB
            Status((if (usb) "USB" else "Wi-Fi") + (l.bps?.let { " · ${speed(it)}" } ?: ""), C.success, if (usb) Icons.Usb else Icons.Wifi)
        }
    }
}

// ---- Home ----

@Composable
fun HomeScreen(app: App, go: (String) -> Unit) {
    val devices by app.devices.collectAsState()
    val nearby by app.nearby.collectAsState()
    val stranger by app.usbStranger.collectAsState()
    val transfers by app.transfers.collectAsState()
    val screenPeer by app.screenPeer.collectAsState()
    val main = devices.firstOrNull { it.connected } ?: devices.firstOrNull()
    val moving = transfers.firstOrNull { it.state == State.ACTIVE && it.peer == main?.row?.id }
    val motion = rememberMotion(transfers, main?.row?.id)
    val usb = main?.links?.any { it.transport == Transport.USB } == true
    Page {
        item {
            if (main == null) DeviceStage(
                "Connect your computer", null, "Open the desktop app. It shows a code on its Home screen. You only scan it once.", false, false,
            ) {
                Spacer(Modifier.height(18.dp))
                MainButton("Scan pairing code", Icons.ScanLine, Modifier.fillMaxWidth()) { go("pair") }
            } else DeviceStage(
                main.name, main.name,
                when {
                    screenPeer != null -> "It can see this screen now."
                    !main.connected -> "Not connected. Open the desktop app and it connects by itself."
                    motion.waiting -> "Waiting for someone to accept on ${main.name}."
                    moving != null -> "${if (moving.outgoing) "Sending" else "Receiving"} ${moving.name}"
                    else -> "Connected ${if (usb) "by USB cable" else "over Wi-Fi"}" + (main.links.firstOrNull { (it.transport == Transport.USB) == usb }?.bps?.let { ", ${speed(it)}" } ?: "")
                },
                main.connected, usb, screenPeer != null, motion,
                Modifier.clip(RoundedCornerShape(28.dp)).clickable(onClickLabel = "Device details") { go("device/${main.row.id}") },
            ) {
                Spacer(Modifier.height(18.dp))
                if (screenPeer != null) MainButton("Stop mirroring", Icons.Square, Modifier.fillMaxWidth()) { com.mdlink.app.screen.ScreenService.stop(app) }
                else if (main.connected) MainButton("Send files", Icons.Send, Modifier.fillMaxWidth()) { go("share") }
                else MainButton("Connect", Icons.RefreshCw, Modifier.fillMaxWidth()) { app.act { it.connect(main.row.id) } }
            }
        }
        if (main != null) item { SetupCard(app) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(Icons.Monitor, "Mirror", Modifier.weight(1f)) { go("mirror") }
                Tile(Icons.Clapperboard, "Media", Modifier.weight(1f)) { go("media") }
                Tile(Icons.Folder, "Files", Modifier.weight(1f)) { go("files") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(Icons.MousePointer2, "Touchpad", Modifier.weight(1f)) { go("touchpad") }
                Tile(Icons.Presentation, "Slides", Modifier.weight(1f)) { go("slides") }
                Tile(Icons.ScanText, "Scan", Modifier.weight(1f)) { app.capture.value = CaptureJob("scan"); go("capture") }
            }
        }
        if (main != null) item { HandInvite(app) { go("hand") } }
        val running = transfers.filter { !it.state.finished }
        if (running.isNotEmpty()) {
            item { Section("In progress", "See all") { go("transfers") } }
            items(running.take(3), { it.id }) { TransferCard(app, it) }
        }
        val near = listOfNotNull(stranger) + nearby.filter { it.id != stranger?.id }
        if (near.isNotEmpty()) {
            item { Section("Nearby, not paired") }
            item { NearbyList(app, near, stranger?.id) }
        }
    }
}

/** Re-reads something Android changes outside this app each time the user returns. */
@Composable
private fun <T> onReturn(read: () -> T): T {
    var v by remember { mutableStateOf(read()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { v = read(); onPauseOrDispose {} }
    return v
}

private fun noteSettings(app: App) = if (android.os.Build.VERSION.SDK_INT >= 30)
    android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, android.content.ComponentName(app, NoteService::class.java).flattenToString())
else android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

@android.annotation.SuppressLint("BatteryLife") // Keeping the link to a paired computer is what this app is for.
private fun awakeSettings(app: App) = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${app.packageName}"))
private fun staysAwake(app: App) = app.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)

/** What is still missing for phone and computer to work as one. It goes away when both are on, or when the user closes it. */
@Composable
private fun SetupCard(app: App) {
    val c = LocalContext.current
    val prefs by app.prefs.collectAsState()
    val notes = onReturn { NoteService.allowed(app) }
    val awake = onReturn { staysAwake(app) }
    if (prefs.setupDone || (notes && awake)) return
    fun open(i: android.content.Intent) { runCatching { c.startActivity(i) }.onFailure { app.notice("NO_APP", "Open it in Android’s settings for this app.") } }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Make them work as one", Modifier.weight(1f), style = Type.section)
            IconAction(Icons.X, "Close", C.muted) { app.act { kotlinx.coroutines.runBlocking { app.prefStore.save(prefs.copy(setupDone = true)) } } }
        }
        Step("Notifications on your computer", "See and answer messages and calls there, and control music.", notes) { open(noteSettings(app)) }
        Step("Stay connected", "Android may otherwise cut the link while the phone sleeps.", awake) { open(awakeSettings(app)) }
    }
}

@Composable
private fun Step(title: String, text: String, done: Boolean, go: () -> Unit) = Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(title, style = Type.item); Text(text, color = C.muted, style = Type.small) }
    Spacer(Modifier.width(12.dp))
    if (done) Glyph(Icons.Check, C.success) else QuietButton("Turn on") { go() }
}

@Composable
private fun Tile(icon: ImageVector, label: String, m: Modifier, onClick: () -> Unit) = Panel(m, onClick) {
    Glyph(icon, C.link, 26)
    Spacer(Modifier.height(18.dp))
    Text(label, style = Type.item)
}

@Composable
fun NearbyList(app: App, list: List<DeviceInfo>, usb: String?) = Panel(pad = 6) {
    for (d in list) Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        MiniDevice(d.kind, false)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, style = Type.item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (d.id == usb) "${d.os} · on the USB cable" else d.os, color = C.muted, style = Type.small)
        }
        var busy by remember(d.id) { mutableStateOf(false) }
        QuietButton(if (busy) "Pairing…" else "Pair") {
            if (!busy) { busy = true; app.act { try { it.pairNearby(d.id) } finally { busy = false } } }
        }
    }
}

// ---- Devices ----

@Composable
fun DevicesScreen(app: App, go: (String) -> Unit) {
    val devices by app.devices.collectAsState()
    val nearby by app.nearby.collectAsState()
    val stranger by app.usbStranger.collectAsState()
    Page {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Title("Devices", Modifier.weight(1f))
                MainButton("Add", Icons.Plus) { go("pair") }
            }
        }
        if (devices.isEmpty()) item { Panel { Empty(Icons.MonitorSmartphone, "No paired devices", "Paired devices can reconnect by themselves. You stay in control of every transfer.") } }
        items(devices, { it.row.id }) { d ->
            Panel(onClick = { go("device/${d.row.id}") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MiniDevice(d.row.kind, d.connected)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) { Text(d.name, style = Type.item); LinkLine(d) }
                    Glyph(Icons.ChevronRight, C.muted)
                }
            }
        }
        val near = listOfNotNull(stranger) + nearby.filter { it.id != stranger?.id }
        item { Section("Nearby, not paired") }
        item {
            if (near.isEmpty()) Text("Nothing found. Open the app on the other device, on the same Wi-Fi.", color = C.muted, style = Type.body)
            else NearbyList(app, near, stranger?.id)
        }
    }
}

@Composable
fun DeviceScreen(app: App, id: String, back: () -> Unit) {
    val devices by app.devices.collectAsState()
    val d = devices.find { it.row.id == id } ?: return LaunchedEffect(Unit) { back() }
    var name by remember(id) { mutableStateOf(d.name) }
    var removing by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf(false) }
    Page {
        item { BackTitle(d.name, back) }
        item {
            Panel {
                LinkLine(d)
                for (l in d.links) Text(
                    "${if (l.transport == Transport.USB) "USB cable" else l.address}${l.rttMs?.let { " · ${"%.0f".format(it)} ms delay" } ?: ""}", color = C.muted, style = Type.small,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (d.connected) {
                        QuietButton("Disconnect", Icons.Power) { app.act { it.disconnect(id) } }
                        QuietButton(if (measuring) "Measuring…" else "Test speed", Icons.Gauge) {
                            if (!measuring) { measuring = true; app.act { try { it.measure(id) } finally { measuring = false } } }
                        }
                    } else MainButton("Connect", Icons.RefreshCw) { app.act { it.connect(id) } }
                }
            }
        }
        item {
            Panel {
                OutlinedTextField(name, { name = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("Name on this phone") }, singleLine = true)
                if (name.trim() != d.name && name.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    MainButton("Save name") { app.updateDevice(id) { it.copy(alias = name.trim()) } }
                }
                Spacer(Modifier.height(8.dp))
                Toggle("Accept files automatically", "Save files from this device without asking each time.", d.row.autoAccept) { on -> app.updateDevice(id) { it.copy(autoAccept = on) } }
            }
        }
        item {
            Panel {
                Text("${d.row.os} · paired ${date(d.row.pairedAt)} · last seen ${date(d.row.lastSeen)}", color = C.muted, style = Type.small)
                Spacer(Modifier.height(6.dp))
                Text("Fingerprint ${id.take(16).chunked(4).joinToString(" ")}", color = C.muted, style = Type.small)
                Spacer(Modifier.height(12.dp))
                QuietButton("Remove pairing", Icons.Trash2, tint = C.danger) { removing = true }
            }
        }
    }
    if (removing) AlertDialog(
        { removing = false }, { TextButton({ removing = false; back(); app.act { it.unpair(id) } }) { Text("Remove", color = C.danger) } },
        dismissButton = { TextButton({ removing = false }) { Text("Keep") } }, title = { Text("Remove ${d.name}?") },
        text = { Text("It loses access immediately, and running transfers stop. You can pair again later.") }, containerColor = C.surface,
    )
}

fun date(ms: Long): String = android.text.format.DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), 60_000L).toString()

// ---- Instant Share ----

@Composable
fun ShareScreen(app: App, go: (String) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("send") }
    val devices by app.devices.collectAsState()
    val shared by app.shared.collectAsState()
    val transfers by app.transfers.collectAsState()
    val sources = shared?.sources.orEmpty()
    var chosen by remember { mutableStateOf(setOf<String>()) }
    val online = devices.filter { it.connected }
    // Files may wait for a device that is away; text and links go now or not at all.
    val near = chosen.filter { c -> online.any { it.row.id == c } }.toSet()
    LaunchedEffect(devices.map { it.row.id to it.connected }) { chosen = chosen.filter { c -> devices.any { it.row.id == c } }.toSet().ifEmpty { online.ifEmpty { devices }.take(1).map { it.row.id }.toSet() } }
    fun add(s: List<Source>) { if (s.isEmpty()) app.notice("NOT_FOUND", "Nothing readable was selected.") else app.shared.value = Shared((app.shared.value?.sources.orEmpty() + s).distinctBy { it.ref }) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u -> if (u.isNotEmpty()) app.act { add(app.files.describe(u)) } }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { u -> if (u.isNotEmpty()) app.act { add(app.files.describe(u)) } }
    val sharedText by app.sharedText.collectAsState()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) app.act { add(app.files.describeTree(u)) } }
    Page {
        item { Title("Share") }
        item { Choice(listOf("send" to "Send", "receive" to "Receive"), tab) { tab = it } }
        if (tab == "send") {
            sharedText?.let { t -> item { SharedTextPanel(app, t, online, near) } }
            item {
                Panel {
                    if (sources.isEmpty()) Text("Choose what to send. Files go straight to the other device, never through a server.", color = C.muted, style = Type.body)
                    else {
                        for (s in sources.take(4)) Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Icons.File, C.muted, 18); Spacer(Modifier.width(10.dp))
                            Text(s.name, Modifier.weight(1f), style = Type.body, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            Spacer(Modifier.width(10.dp)); Text(bytes(s.size), color = C.muted, style = Type.small)
                        }
                        if (sources.size > 4) Text("and ${sources.size - 4} more", color = C.muted, style = Type.small)
                        TextButton({ app.shared.value = null }) { Text("Clear selection", color = C.link) }
                    }
                    Spacer(Modifier.height(12.dp))
                    // Android's own photo picker: this app sees only what is picked, and needs no permission.
                    QuietButton("Photos and videos", Icons.Image, Modifier.fillMaxWidth()) {
                        pickPhotos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuietButton("Files", Icons.File, Modifier.weight(1f)) { pickFiles.launch(arrayOf("*/*")) }
                        QuietButton("Folder", Icons.Folder, Modifier.weight(1f)) { pickFolder.launch(null) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuietButton("Camera", Icons.Camera, Modifier.weight(1f)) { app.capture.value = CaptureJob("photo"); go("capture") }
                        QuietButton("Scan", Icons.ScanText, Modifier.weight(1f)) { app.capture.value = CaptureJob("scan"); go("capture") }
                    }
                }
            }
            item { Section("Send to") }
            if (devices.isEmpty()) item {
                Panel { Empty(Icons.WifiOff, "No paired device", "Pair a device first.", "Pair a device") { go("pair") } }
            } else item {
                Panel(pad = 6) {
                    for (d in devices.sortedByDescending { it.connected }) Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { chosen = if (d.row.id in chosen) chosen - d.row.id else chosen + d.row.id }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiniDevice(d.row.kind, d.connected); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) { Text(d.name, style = Type.item); if (d.connected) LinkLine(d) else Text("Goes when it is back", color = C.muted, style = Type.small) }
                        Checkbox(d.row.id in chosen, null)
                    }
                }
            }
            item {
                val total = sources.sumOf { it.size }
                MainButton(
                    if (sources.isEmpty()) "Send" else "Send ${sources.size} ${if (sources.size == 1) "file" else "files"} · ${bytes(total)}",
                    Icons.Send, Modifier.fillMaxWidth(), sources.isNotEmpty() && chosen.isNotEmpty(),
                ) { app.act({ app.shared.value = null; go("transfers") }) { n -> chosen.forEach { n.transfers.send(it, sources) }; if (near.size < chosen.size) app.notice("LATER", "Saved. It goes by itself when the computer is back.") } }
            }
            item {
                val c = LocalContext.current
                val clip = c.getSystemService(android.content.ClipboardManager::class.java)
                QuietButton("Send what I copied", Icons.Clipboard, Modifier.fillMaxWidth()) {
                    // Read only on this tap; Android shows its own notice when it happens.
                    val text = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    val picture = clip.primaryClipDescription?.hasMimeType("image/*") == true
                    if (text.isNullOrEmpty() && !picture) app.notice("CLIPBOARD", "The clipboard is empty.")
                    else if (near.isEmpty()) app.notice("UNREACHABLE", "No connected device is selected.")
                    else app.act({ app.notice("CLIPBOARD", "Sent. Paste it on the computer.") }) { n ->
                        if (picture) { val b = ClipPictures.get(c) ?: throw LinkException("NOT_FOUND", "This picture cannot be read."); near.forEach { n.sendPicture(it, b) } }
                        else near.forEach { n.sendClipboard(it, text!!) }
                    }
                }
            }
        } else {
            val mine = transfers.filter { !it.outgoing }
            item { Panel { Text("Files arrive in Download / ${app.getString(R.string.app_name)}. You are asked first, unless you allow a device to send without asking.", color = C.muted, style = Type.body) } }
            if (mine.isEmpty()) item { Empty(Icons.Download, "Nothing received yet", "Send something from your computer and it appears here.") }
            items(mine, { it.id }) { TransferCard(app, it) }
        }
    }
}

/** A link or text that another app shared with us. */
@Composable
private fun SharedTextPanel(app: App, t: SharedText, online: List<DeviceUi>, chosen: Set<String>) = Panel {
    val to = online.filter { it.row.id in chosen }
    val name = to.singleOrNull()?.name ?: "${to.size} devices"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (t.link != null) Icons.Link else Icons.Clipboard, C.link); Spacer(Modifier.width(12.dp))
        Text(t.link ?: t.text, Modifier.weight(1f), style = Type.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
        IconAction(Icons.X, "Remove", C.muted) { app.sharedText.value = null }
    }
    Spacer(Modifier.height(12.dp))
    fun send(done: String, f: (Node, String) -> Unit) = app.act({ app.sharedText.value = null; app.notice("LINK", done) }) { n -> to.forEach { f(n, it.row.id) } }
    if (to.isEmpty()) Text(if (online.isEmpty()) "Connect your computer to send this." else "Choose a device below.", color = C.muted, style = Type.body)
    else {
        t.link?.let { url -> MainButton("Open on $name", Icons.Link, Modifier.fillMaxWidth()) { send("Link sent to $name.") { n, id -> n.openLink(id, url) } }; Spacer(Modifier.height(10.dp)) }
        QuietButton("Copy to its clipboard", Icons.Clipboard, Modifier.fillMaxWidth()) { send("Copied to the clipboard of $name.") { n, id -> n.sendClipboard(id, t.text) } }
    }
}

// ---- Transfers ----

@Composable
fun TransfersScreen(app: App) {
    val all by app.transfers.collectAsState()
    val (old, now) = all.partition { it.state.finished }
    val devices by app.devices.collectAsState()
    val peer = devices.find { d -> d.row.id == now.firstOrNull()?.peer } ?: devices.firstOrNull { it.connected }
    Page {
        item { Title("Transfers") }
        if (all.isEmpty()) item { Empty(Icons.ArrowUpDown, "No transfers yet", "Everything you send and receive is listed here.") }
        // The files on their way, and the moment they arrive.
        if (peer != null) item(key = "stage") {
            val m = rememberMotion(all, peer.row.id)
            val t = now.firstOrNull { it.peer == peer.row.id && it.state != State.INCOMING }
            AnimatedVisibility(t != null || m.arrived != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                DeviceStage(
                    if (m.arrived == true) "Delivered to ${peer.name}" else if (m.arrived == false) "Received from ${peer.name}" else if (t?.outgoing == false) "From ${peer.name}" else "To ${peer.name}", peer.name,
                    if (m.arrived != null) "Every byte was checked." else if (m.waiting) "Waiting for someone to accept." else t?.name ?: "",
                    peer.connected, peer.links.any { it.transport == Transport.USB }, motion = m,
                )
            }
        }
        items(now, { it.id }) { Box(Modifier.animateItem()) { TransferCard(app, it) } }
        if (old.isNotEmpty()) item { Section("History", "Clear") { app.act { n -> app.dao.deleteTransfers(n.transfers.clearHistory()); app.refresh() } } }
        items(old, { it.id }) { Box(Modifier.animateItem()) { TransferCard(app, it) } }
    }
}

@Composable
fun TransferCard(app: App, t: TransferView) = Panel(
    // The whole card fills up as the file moves: warm for sending, cool for receiving.
    fill = if (t.state.finished || t.state == State.INCOMING || t.total == 0L) 0f else t.done.toFloat() / t.total,
    fillColor = if (t.state != State.ACTIVE) C.muted.copy(alpha = .15f) else if (t.outgoing) C.primary.copy(alpha = .26f) else C.cool.copy(alpha = .24f),
) {
    val c = LocalContext.current
    val done = t.state == State.DONE
    val bad = t.state == State.FAILED
    val here = app.devices.collectAsState().value.any { it.row.id == t.peer && it.connected }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Badge(if (t.outgoing) Icons.Upload else Icons.Download, if (bad) C.danger else if (t.outgoing) C.link else C.cool, 44)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name, style = Type.item, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                "${if (t.outgoing) "To" else "From"} ${t.peerName}${if (t.files > 1) " · ${t.files} files" else ""} · ${bytes(t.total)}",
                color = C.muted, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        when (t.state) {
            State.ACTIVE, State.WAITING -> IconAction(Icons.Pause, "Pause") { app.act { it.transfers.pause(t.id) } }
            State.PAUSED, State.INTERRUPTED -> IconAction(Icons.Play, "Resume", C.link) { app.act { it.transfers.resume(t.id) } }
            else -> {}
        }
        if (!t.state.finished && t.state != State.INCOMING) IconAction(Icons.X, "Cancel") { app.act { it.transfers.cancel(t.id) } }
        if (done && !t.outgoing && t.ref != null) TextButton({ openRef(c, t.ref!!) }) { Text("Open", color = C.link) }
    }
    if (t.state == State.INCOMING) {
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MainButton("Accept", Icons.Check, Modifier.weight(1f)) { app.act { it.transfers.answer(t.id, true) } }
            QuietButton("Decline", null, Modifier.weight(1f)) { app.act { it.transfers.answer(t.id, false) } }
        }
    } else if (!t.state.finished) {
        Spacer(Modifier.height(12.dp))
        val f = if (t.total == 0L) 0f else t.done.toFloat() / t.total
        val eta = if (t.state == State.ACTIVE && t.bps > 0) (t.total - t.done) / t.bps else null
        Text(when (t.state) {
            // The last bytes are written to storage and compared with the original.
            State.ACTIVE -> if (t.total > 0 && t.done == t.total) "Saving and checking" else "${bytes(t.done)} of ${bytes(t.total)} · ${speed(t.bps)}${eta?.let { " · ${time(it)} left" } ?: ""}"
            State.PAUSED -> "Paused at ${(f * 100).toInt()}%"
            State.INTERRUPTED -> "Interrupted at ${(f * 100).toInt()}%. ${advice("CONNECTION_LOST")}"
            else -> if (here) "Waiting for ${t.peerName}" else "Goes by itself when ${t.peerName} is back"
        }, Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(f.coerceIn(0f, 1f), 0f..1f) }, color = if (t.state == State.ACTIVE) C.text else C.muted, style = Type.small)
    } else {
        Spacer(Modifier.height(8.dp))
        when (t.state) {
            State.DONE -> Status("Verified${if (t.bps > 0) " · ${speed(t.bps)} average" else ""} · ${date(t.created)}", C.success, Icons.ShieldCheck)
            State.REJECTED -> Status("Declined", C.muted, Icons.X)
            State.CANCELLED -> Status("Cancelled", C.muted, Icons.X)
            else -> Text("${t.error ?: "Failed"}. ${advice(t.errorCode ?: "")}", color = C.danger, style = Type.small)
        }
    }
}

fun time(s: Double): String = when {
    s < 1 -> "1 s"
    s < 60 -> "${s.toInt()} s"
    s < 3600 -> "${(s / 60).toInt()} min ${(s % 60).toInt()} s"
    else -> "${(s / 3600).toInt()} h ${(s % 3600 / 60).toInt()} min"
}

// ---- Mirror ----

@Composable
fun ScreenLiveCard(app: App) = Panel {
    val peer by app.screenPeer.collectAsState()
    val name = app.devices.collectAsState().value.find { it.row.id == peer }?.name ?: "your computer"
    Status("Live", C.success)
    Spacer(Modifier.height(6.dp))
    Text("$name can see this screen", style = Type.section)
    Spacer(Modifier.height(12.dp))
    QuietButton("Stop mirroring", Icons.Square, tint = C.danger) { com.mdlink.app.screen.ScreenService.stop(app) }
}

@Composable
fun MirrorScreen(app: App, back: () -> Unit) {
    val c = LocalContext.current
    val peer by app.screenPeer.collectAsState()
    val on = app.devices.collectAsState().value.filter { it.connected && it.row.kind == "desktop" }
    val control by InputService.on.collectAsState()
    Page {
        item { BackTitle("Mirror", back) }
        if (peer != null) item { ScreenLiveCard(app) }
        else if (on.isEmpty()) item { Panel { Empty(Icons.WifiOff, "No computer is connected", "Open the desktop app and connect first.") } }
        else items(on, { it.row.id }) { d ->
            DeviceStage(
                "Show this phone on ${d.name}", d.name, "Picture and sound appear there live. Choose Entire screen when Android asks.",
                true, d.links.any { it.transport == Transport.USB },
            ) {
                Spacer(Modifier.height(18.dp))
                MainButton("Start mirroring", Icons.Monitor, Modifier.fillMaxWidth()) { app.screenAsk.value = ScreenAsk(d.row.id, Msg.StartScreenStream(1600, 60, 8_000_000, true)) }
                Spacer(Modifier.height(12.dp))
                Text("Protected video, such as Netflix, and most banking apps appear black.", color = C.muted, style = Type.small)
            }
        }
        item {
            if (control) Panel {
                Status("Control from the computer is on", C.success, Icons.Check)
                Spacer(Modifier.height(8.dp))
                QuietButton("Open accessibility settings", Icons.Settings) { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            } else PermissionCard(
                Icons.Keyboard, "Control from the computer",
                "Not needed to show the screen. To also let the computer tap and type here, turn on “Control from computer” in Android’s accessibility settings. It only works while you are mirroring to a paired computer.",
                "Open settings",
            ) { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
    }
}

// ---- Media ----

@Composable
fun MediaScreen(app: App, back: () -> Unit) {
    var kind by rememberSaveable { mutableStateOf("video") }
    var allowed by remember(kind) { mutableStateOf(app.files.canRead(kind)) }
    val list by produceState<List<MediaItem>?>(null, kind, allowed) {
        value = null
        value = if (!allowed) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.files.media(kind, "", 0, 500).first }.getOrDefault(emptyList()) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = app.files.canRead(kind) }
    val to = app.devices.collectAsState().value.firstOrNull { it.connected && it.row.kind == "desktop" }
    Page {
        item { BackTitle("Media", back) }
        item { Choice(listOf("video" to "Videos", "audio" to "Music"), kind) { kind = it } }
        if (!allowed) item {
            PermissionCard(if (kind == "video") Icons.Film else Icons.Music, "Play your ${if (kind == "video") "videos" else "music"} on the computer",
                "Allow access and your paired computers can list and play them, streamed directly without copying the file first. Videos saved inside apps such as YouTube or Netflix stay private to those apps.") { ask.launch(app.files.permission(kind)) }
        } else if (list?.isEmpty() == true) item { Empty(Icons.Film, "Nothing here", "This phone has no ${if (kind == "video") "videos" else "music"} that apps may read.") }
        else item {
            Text(if (to == null) "Connect to a computer to play these on it." else "Tap to play on ${to.name}.", color = C.muted, style = Type.body)
        }
        items(list.orEmpty(), { it.id }) { m ->
            Panel(pad = 10, onClick = {
                if (to == null) app.notice("UNREACHABLE", "No computer is connected.")
                else app.act({ app.notice("PLAYING", "Playing on ${to.name}.") }) { it.send(to.row.id, Msg.StartMediaStream(m)) }
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Thumb(app, m)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = Type.item, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(time(m.durationMs / 1000.0).takeIf { m.durationMs > 0 }, bytes(m.size), "${m.width}×${m.height}".takeIf { m.width > 0 }).joinToString(" · "), color = C.muted, style = Type.small)
                    }
                    Glyph(Icons.Play, C.link)
                }
            }
        }
    }
}

@Composable
private fun Thumb(app: App, m: MediaItem) {
    val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, m.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.files.thumbnail(m.id)?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        }?.let { b -> b.asImageBitmap() }
    }
    Box(Modifier.size(104.dp, 62.dp).clip(RoundedCornerShape(12.dp)).background(C.raised), Alignment.Center) {
        img?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
            ?: Glyph(if (m.id.startsWith("audio")) Icons.Music else Icons.Film, C.muted)
    }
}

// ---- Files ----

@Composable
fun FilesScreen(app: App, back: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf("computer") }
    Page {
        item { BackTitle("Files", back) }
        item { Choice(listOf("computer" to "On the computer", "phone" to "Shared from here"), tab) { tab = it } }
        if (tab == "phone") sharedFolders(app) else item { RemoteFiles(app) }
    }
}

private fun LazyListScope.sharedFolders(app: App) {
    item {
        val prefs by app.prefs.collectAsState()
        val c = LocalContext.current
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
            if (u != null) {
                c.contentResolver.takePersistableUriPermission(u, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                app.act { kotlinx.coroutines.runBlocking { app.prefStore.save(app.prefs.value.let { it.copy(folders = it.folders + u.toString()) }) } }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Paired computers can browse these folders and the media you allow, read-only. Nothing else.", color = C.muted, style = Type.body)
            for (f in prefs.folders) Panel(pad = 8) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(8.dp)); Glyph(Icons.Folder, C.link); Spacer(Modifier.width(12.dp))
                    Text(android.net.Uri.decode(f).substringAfterLast(':').ifEmpty { "Whole storage" }, Modifier.weight(1f), style = Type.item, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    IconAction(Icons.X, "Stop sharing") {
                        runCatching { c.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(f), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        app.act { kotlinx.coroutines.runBlocking { app.prefStore.save(app.prefs.value.let { it.copy(folders = it.folders - f) }) } }
                    }
                }
            }
            MainButton("Share a folder", Icons.FolderPlus) { pick.launch(null) }
        }
    }
}

@Composable
private fun RemoteFiles(app: App) {
    val on = app.devices.collectAsState().value.firstOrNull { it.connected && it.row.kind == "desktop" }
        ?: return Empty(Icons.WifiOff, "No computer is connected", "Open the desktop app and connect first.")
    var stack by remember(on.row.id) { mutableStateOf(listOf("" to on.name)) }
    var list by remember { mutableStateOf<List<FsEntry>?>(null) }
    var query by remember(stack) { mutableStateOf("") }
    LaunchedEffect(stack) { list = null; app.act { list = it.listFiles(on.row.id, stack.last().first) } }
    androidx.activity.compose.BackHandler(stack.size > 1) { stack = stack.dropLast(1) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (stack.size > 1) IconAction(Icons.ChevronLeft, "Up", C.text) { stack = stack.dropLast(1) }
            Text(stack.last().second, style = Type.section, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if ((list?.size ?: 0) > 8) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search this folder") }, singleLine = true)
        val shown = list?.filter { it.name.contains(query, true) }
        if (shown == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (shown.isEmpty()) Empty(Icons.Folder, "Nothing here", if (query.isEmpty()) "This folder is empty." else "No name matches.")
        else Panel(pad = 4) {
            for (f in shown.take(500)) Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (f.dir) Modifier.clickable { stack = stack + (f.path to f.name) } else Modifier).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(if (f.dir) Icons.Folder else Icons.File, if (f.dir) C.link else C.muted); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = Type.body, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    if (!f.dir) Text(bytes(f.size), color = C.muted, style = Type.small)
                }
                if (stack.size > 1 || !f.dir) IconAction(Icons.Download, "Download ${f.name}", C.link) { app.act({ app.notice("PULL", "Downloading ${f.name}.") }) { it.pullFiles(on.row.id, listOf(f.path)) } }
            }
        }
    }
}

// ---- Settings ----

@Composable
fun SettingsScreen(app: App) {
    val context = LocalContext.current
    val p by app.prefs.collectAsState()
    fun save(n: Prefs) { app.act { kotlinx.coroutines.runBlocking { app.prefStore.save(n) } } }
    var name by remember(p.name) { mutableStateOf(p.name) }
    Page {
        item { Title("Settings") }
        item {
            Panel {
                OutlinedTextField(name, { name = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("This phone’s name") }, singleLine = true)
                if (name.trim() != p.name && name.isNotBlank()) { Spacer(Modifier.height(10.dp)); MainButton("Save name") { save(p.copy(name = name)) } }
            }
        }
        item {
            Panel {
                Toggle("Stay connected in the background", "Shows a small notification while running. Turn off to disconnect when the app is closed.", p.background) { save(p.copy(background = it)) }
                if (!onReturn { staysAwake(app) }) Step("Stay connected while the phone sleeps", "Android limits apps to save battery. This lets the link stay open.", false) { runCatching { context.startActivity(awakeSettings(app)) } }
                Toggle("Accept what the computer copies", "Text or a picture sent by a paired device replaces this phone’s clipboard.", p.acceptClipboard) { save(p.copy(acceptClipboard = it)) }
            }
        }
        item { Section("On your computer") }
        item {
            Panel {
                val allowed = onReturn { NoteService.allowed(app) }
                if (allowed) Toggle("Notifications and music", "Shows them on connected computers, where you can answer, dismiss and control them. Codes for signing in stay hidden: Android does not share them.", p.notes) { on ->
                    app.act { kotlinx.coroutines.runBlocking { app.prefStore.save(p.copy(notes = on)); app.prefs.value = p.copy(notes = on) }; NoteService.active?.restart() }
                } else Step("Notifications and music", "See, answer and control them on your computer. Android asks for notification access.", false) { runCatching { context.startActivity(noteSettings(app)) } }
                if (android.os.Build.VERSION.SDK_INT >= 33) Step("Copy to computer button", "Adds a button to the phone’s Quick Settings that sends the text or picture you copied, from any app.", false) {
                    context.getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(
                        android.content.ComponentName(app, ClipTile::class.java), app.getString(R.string.tile_label), android.graphics.drawable.Icon.createWithResource(app, R.drawable.ic_notify), context.mainExecutor) {}
                } else Text("Add “Copy to computer” to Quick Settings to send what you copied from any app.", color = C.muted, style = Type.small)
            }
        }
        item { Section("Appearance") }
        item { Choice(listOf("dark" to "Dark", "light" to "Light", "system" to "System"), p.theme) { save(p.copy(theme = it)) } }
        item { Section("Privacy") }
        item {
            Panel {
                Text("Everything travels directly between your paired devices, encrypted with TLS 1.3. There is no account, no server and no tracking. This phone’s key is held by the Android Keystore and never leaves it.", color = C.muted, style = Type.body)
                Spacer(Modifier.height(8.dp))
                Text("Version ${app.packageManager.getPackageInfo(app.packageName, 0).versionName} · ID ${app.node.collectAsState().value?.host?.identity?.id?.take(8) ?: "…"}", color = C.muted, style = Type.small)
            }
        }
    }
}
