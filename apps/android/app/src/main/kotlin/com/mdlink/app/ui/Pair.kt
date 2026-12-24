package com.mdlink.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.mdlink.app.App
import com.mdlink.core.Event
import com.mdlink.core.QrPayload
import java.util.concurrent.Executors

@Composable
fun PairScreen(app: App, back: () -> Unit) {
    var tab by remember { mutableStateOf("scan") }
    var found by remember { mutableStateOf<QrPayload?>(null) }
    var busy by remember { mutableStateOf(false) }
    Page {
        item { BackTitle("Add device", back) }
        item { Choice(listOf("scan" to "Scan code", "show" to "Show my code"), tab) { tab = it } }
        item {
            if (tab == "scan") Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("On the computer, open the app and choose Add device. Point the camera at the code.", color = C.muted, style = Type.body)
                Scanner(app, found == null && !busy) { text -> runCatching { QrPayload.parse(text) }.onSuccess { found = it } }
            } else MyCode(app)
        }
        item { Text("No camera? Both devices also appear under Nearby in Devices. Tap Pair there and compare the six digits.", color = C.muted, style = Type.small) }
    }
    found?.let { q ->
        AlertDialog(
            { if (!busy) found = null },
            {
                TextButton({
                    busy = true
                    app.act { n -> try { n.pairWithQr(q); found = null; app.scope.launchMain(back) } finally { busy = false; found = null } }
                }, enabled = !busy) { Text(if (busy) "Pairing…" else "Pair", color = C.link) }
            },
            dismissButton = { TextButton({ found = null }, enabled = !busy) { Text("Cancel") } },
            title = { Text("Pair with ${q.name.ifBlank { "this computer" }}?") },
            text = { Text("Only pair with a device you own or trust. Paired devices can browse what you share and ask to send files.\n\nFingerprint ${q.id.take(16).chunked(4).joinToString(" ")}") },
            containerColor = C.surface,
        )
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchMain(f: () -> Unit) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).let { s -> s.coroutineContext[kotlinx.coroutines.Job]; android.os.Handler(android.os.Looper.getMainLooper()).post(f) }
}

@Composable
private fun MyCode(app: App) {
    var uri by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        app.act { uri = it.newQr() }
        onDispose { app.node.value?.cancelQr() }
    }
    // The secret inside expires, so replace the picture before it does.
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(110_000); app.act { uri = it.newQr() } } }
    val img = remember(uri) {
        uri?.let {
            val m = QRCodeWriter().encode(it, BarcodeFormat.QR_CODE, 0, 0)
            val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
            Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Text("Scan this with another phone. Each code works once, for two minutes.", color = C.muted, style = Type.body)
        Box(Modifier.size(280.dp).clip(RoundedCornerShape(CardRadius)).background(Color.White), Alignment.Center) {
            img?.let { Image(it, "Pairing QR code", Modifier.fillMaxSize(), filterQuality = FilterQuality.None) }
        }
    }
}

@Composable
private fun Scanner(app: App, active: Boolean, onText: (String) -> Unit) {
    val c = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (!it) app.notice("PERMISSION_DENIED", "The camera is off for this app. Allow it in Android settings, or pair from Nearby.")
    }
    if (!allowed) return PermissionCard(Icons.ScanLine, "Use the camera to scan", "The camera is only used on this screen, to read the pairing code. Nothing is recorded.") { ask.launch(Manifest.permission.CAMERA) }
    val live by rememberUpdatedState(active)
    val deliver by rememberUpdatedState(onText)
    val view = remember { PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        com.mdlink.app.hand.Hands.pause(true)
        val worker = Executors.newSingleThreadExecutor()
        val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
        val main = ContextCompat.getMainExecutor(c)
        val future = ProcessCameraProvider.getInstance(c)
        future.addListener({
            runCatching {
                val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
                val frames = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                frames.setAnalyzer(worker) { img -> img.use { i -> if (live) decode(reader, i)?.let { t -> main.execute { if (live) deliver(t) } } } }
                future.get().run { unbindAll(); bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, frames) }
            }.onFailure { app.notice("CAMERA", "The camera could not start. Pair from Nearby instead.") }
        }, main)
        onDispose { runCatching { future.get().unbindAll() }; com.mdlink.app.hand.Hands.pause(false); worker.shutdown() }
    }
    AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(CardRadius)))
}

private fun decode(r: MultiFormatReader, i: ImageProxy): String? {
    val p = i.planes[0]
    val b = p.buffer
    val data = ByteArray(b.remaining()).also(b::get)
    val src = PlanarYUVLuminanceSource(data, p.rowStride, data.size / p.rowStride, 0, 0, minOf(i.width, p.rowStride), minOf(i.height, data.size / p.rowStride), false)
    return try { r.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text } catch (_: com.google.zxing.NotFoundException) { null } finally { r.reset() }
}

@Composable
fun CodeDialog(app: App, e: Event.PairingCode) {
    var sent by remember(e) { mutableStateOf(false) }
    AlertDialog(
        {}, { TextButton({ sent = true; app.node.value?.answerCode(true) }, enabled = !sent) { Text(if (sent) "Waiting…" else "They match", color = C.link) } },
        dismissButton = { TextButton({ app.node.value?.answerCode(false); app.pairingCode.value = null }) { Text("Cancel") } },
        title = { Text("Pair with ${e.device.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Check that ${e.device.name} shows the same number.")
                Text(e.code.chunked(3).joinToString(" "), color = C.text, fontSize = 36.sp, letterSpacing = 3.sp)
                if (sent) Text("Now confirm on the other device.", color = C.muted, style = Type.small)
            }
        },
        containerColor = C.surface,
    )
}
