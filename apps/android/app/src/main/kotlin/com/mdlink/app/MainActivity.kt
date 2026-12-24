package com.mdlink.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import com.mdlink.app.screen.ScreenService
import com.mdlink.app.ui.*
import com.mdlink.core.Msg
import com.mdlink.core.Names
import com.mdlink.core.State as TransferState
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as App
    private var route by mutableStateOf(listOf("home"))

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        saved?.getStringArrayList("route")?.let { route = it }
        if (saved == null) handle(intent)
        setContent {
            val prefs by app.prefs.collectAsState()
            val dark = prefs.theme == "dark" || (prefs.theme == "system" && androidx.compose.foundation.isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(bars, bars)
            }
            AppTheme(prefs.theme) { Root(app, route, ::go, ::back) { if (route.last() == it) back() } }
        }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putStringArrayList("route", ArrayList(route)) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }
    override fun onStart() { super.onStart(); app.visible = true; FastWifi.hold("visible", true); LinkService.start(this); com.mdlink.app.hand.Hands.start(this) }
    override fun onStop() { app.visible = false; FastWifi.hold("visible", false); super.onStop() }

    private fun go(r: String) { route = if (r in TABS) listOf("home", r).distinct() else if (route.last() == r) route else route + r }
    private fun back() { if (route.size > 1) route = route.dropLast(1) }

    private fun handle(i: Intent) {
        i.getStringExtra("open")?.let(::go)
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(1 shl 18)
        if (i.action == Intent.ACTION_SEND && !i.hasExtra(Intent.EXTRA_STREAM) && !text.isNullOrEmpty()) {
            // Apps often put a title before the address, and browsers send only the address.
            val link = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value?.trimEnd('.', ',', ')', '"', '\'')?.takeIf(Names::webLink)
            app.sharedText.value = SharedText(text, link)
            return go("share")
        }
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        app.scope.let { s ->
            Thread {
                // Only content:// is accepted: a file:// link could point into our own private storage.
                val found = runCatching { Files(app) { emptySet() }.describe(uris.filter { it.scheme == "content" }) }.getOrDefault(emptyList())
                if (found.isEmpty()) app.notice("NOT_FOUND", "The shared item could not be read.") else app.shared.value = Shared(found)
            }.start()
        }
        go("share")
    }
}

private val FULL = listOf("capture", "touchpad", "slides")
private val TABS = listOf("home", "devices", "share", "transfers", "settings")

@Composable
private fun Root(app: App, route: List<String>, go: (String) -> Unit, back: () -> Unit, /** Goes back only if this page is still open; a page that is leaving may ask twice. */ close: (String) -> Unit) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { app.notices.collect { n -> snack.showSnackbar(listOf(n.message, advice(n.code)).filter { it.isNotEmpty() }.joinToString(" "), duration = SnackbarDuration.Short) } }
    BackHandler(route.size > 1) { back() }
    // A computer asked for the camera while the app is open, or its notification was tapped.
    val capture by app.capture.collectAsState()
    LaunchedEffect(capture) { if (capture?.peer != null) { Notifications.cancelCapture(app); go("capture") } }

    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { LinkService.start(app) }
    val devices by app.devices.collectAsState()
    // Asked once there is something to notify about, not on first launch.
    LaunchedEffect(devices.isNotEmpty()) {
        if (devices.isNotEmpty() && Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    Column(Modifier.fillMaxSize().background(C.bg).statusBarsPadding().imePadding()) {
        Box(Modifier.weight(1f)) {
            AnimatedContent(route.last(), transitionSpec = {
                // Tabs slide a little towards their side; deeper pages come from the right and leave the same way.
                val order = { r: String -> TABS.indexOf(r).let { if (it < 0) TABS.size else it } }
                val way = if (order(targetState) >= order(initialState)) 1 else -1
                (fadeIn(tween(220, 60)) + slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 9 * way }) togetherWith
                    (fadeOut(tween(110)) + slideOutHorizontally(tween(320, easing = FastOutSlowInEasing)) { -it / 14 * way })
            }, label = "page") { r ->
                when {
                    r == "devices" -> DevicesScreen(app, go)
                    r == "share" -> ShareScreen(app, go)
                    r == "transfers" -> TransfersScreen(app)
                    r == "settings" -> SettingsScreen(app)
                    r == "pair" -> PairScreen(app, back)
                    r == "mirror" -> MirrorScreen(app, back)
                    r == "media" -> MediaScreen(app, back)
                    r == "files" -> FilesScreen(app, back)
                    r == "capture" -> CaptureScreen(app, go) { close("capture") }
                    r == "hand" -> HandScreen(app, back)
                    r == "touchpad" || r == "slides" -> TouchpadScreen(app, r == "slides", back)
                    r.startsWith("device/") -> DeviceScreen(app, r.removePrefix("device/"), back)
                    else -> HomeScreen(app, go)
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter)) { Snackbar(it, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), containerColor = C.raised, contentColor = C.text) }
        }
        val waiting = app.transfers.collectAsState().value.count { it.state == TransferState.INCOMING }
        // The camera and the touchpad need the room, and no accidental taps.
        if (route.last() !in FULL) NavigationBar(containerColor = C.bg, tonalElevation = 0.dp) {
            val here = route.last { it in TABS }
            for ((k, label, icon) in listOf(
                Triple("home", "Home", Icons.House), Triple("devices", "Devices", Icons.MonitorSmartphone), Triple("share", "Share", Icons.Send),
                Triple("transfers", "Transfers", Icons.ArrowUpDown), Triple("settings", "Settings", Icons.Settings),
            )) NavigationBarItem(
                here == k, { go(k) },
                { BadgedBox({ if (k == "transfers" && waiting > 0) Badge { Text("$waiting") } }) { Icon(icon, null) } },
                label = { Text(label, style = Type.small.copy(fontSize = 12.sp), maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = C.onPrimary, selectedTextColor = C.text, indicatorColor = C.primary, unselectedIconColor = C.muted, unselectedTextColor = C.muted,
                ),
            )
        }
    }
    app.pairingCode.collectAsState().value?.let { CodeDialog(app, it) }
    ScreenConsent(app)
    Ringer.by.collectAsState().value?.let { peer ->
        AlertDialog(
            {}, { TextButton({ app.scope.launch { Ringer.stop(app) } }) { Text("Stop ringing", color = C.link) } },
            icon = { Icon(Icons.BellRing, null, tint = C.primary) }, title = { Text("Here I am!") },
            text = { Text("${devices.find { it.row.id == peer }?.name ?: "Your computer"} is looking for this phone.") }, containerColor = C.surface,
        )
    }
}

/** Android's consent dialog for a mirroring request, preceded by our own explanation when a computer asked. */
@Composable
private fun ScreenConsent(app: App) {
    val ask by app.screenAsk.collectAsState()
    val a = ask ?: return
    val name = app.devices.collectAsState().value.find { it.row.id == a.peer }?.name ?: "Your computer"
    fun deny() { app.screenAsk.value = null; app.act { it.send(a.peer, Msg.ScreenState("denied", "The phone did not allow screen capture.")) } }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) { app.screenAsk.value = null; ScreenService.start(app, a.peer, a.params, data) } else deny()
    }
    fun launch() = capture.launch(app.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }
    AlertDialog(
        { deny() },
        { TextButton({ if (a.params.audio && app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) mic.launch(Manifest.permission.RECORD_AUDIO) else launch() }) { Text("Continue", color = C.link) } },
        dismissButton = { TextButton({ deny() }) { Text("Not now") } },
        title = { Text("Show this screen on $name?") },
        text = { Text("$name will see everything on screen, including notifications and passwords you type. Android asks you to confirm next. For sound, it also asks for the audio recording permission; the microphone itself is not used.") },
        containerColor = C.surface,
    )
}
