package com.mdlink.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mdlink.app.App
import com.mdlink.app.CaptureJob
import com.mdlink.app.Captures
import com.mdlink.app.Shared
import com.mdlink.core.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Takes a photo or scans pages, for a computer that asked or to share from here. */
@Composable
fun CaptureScreen(app: App, go: (String) -> Unit, back: () -> Unit) {
    val job = app.capture.collectAsState().value ?: return LaunchedEffect(Unit) { back() }
    val name = app.devices.collectAsState().value.find { it.row.id == job.peer }?.name
    val activity = LocalActivity.current
    fun leave() { app.endCapture(job); back() }
    BackHandler { if (job.shot != null) job.shot = null else leave() }
    // Also when leaving by other ways, but not when the phone is only turned.
    DisposableEffect(job) { onDispose { if (activity?.isChangingConfigurations != true) app.endCapture(job) } }

    fun finish(make: () -> Source) {
        job.answered = true
        app.act({ app.capture.value = null; if (job.peer == null) go("share") else { app.notice("CAPTURE", "Sent to ${name ?: "your computer"}."); back() } }) { n ->
            val s = try { make() } catch (e: Exception) { job.answered = false; throw e }
            if (job.peer != null) n.transfers.send(job.peer, listOf(s), job.req) else app.shared.value = Shared(app.shared.value?.sources.orEmpty() + s)
        }
    }
    val send = if (job.peer != null) "Send" else "Use"

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title(if (job.scan) (if (job.pages.isEmpty()) "Scan a page" else "Page ${job.pages.size + 1}") else "Take a photo")
                if (name != null) Text("For $name", color = C.muted, style = Type.small)
            }
            IconAction(Icons.X, "Cancel", C.text, ::leave)
        }
        Spacer(Modifier.height(10.dp))
        val shot = job.shot
        when {
            shot == null -> Lens(app, Modifier.weight(1f), if (job.scan) "Lay the page on something darker." else "", { job.shot = it }) {
                if (job.pages.isNotEmpty()) QuietButton("$send ${job.pages.size} ${if (job.pages.size == 1) "page" else "pages"}", Icons.Check) { finish { Captures.pdf(app, job.pages.toList()) } }
            }
            job.scan -> PageEditor(app, shot, Modifier.weight(1f), job, send) { finish { Captures.pdf(app, job.pages.toList()) } }
            else -> {
                val img by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, shot) { value = withContext(Dispatchers.IO) { runCatching { Captures.load(shot, 1800).asImageBitmap() }.getOrNull() } }
                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(CardRadius)).background(C.surface), Alignment.Center) {
                    img?.let { Image(it, "Your photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } ?: CircularProgressIndicator()
                }
                Row(Modifier.padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuietButton("Again", Icons.RefreshCw, Modifier.weight(1f)) { shot.delete(); job.shot = null }
                    MainButton(send, Icons.Send, Modifier.weight(1f)) { finish { Captures.photo(app, shot) } }
                }
            }
        }
    }
}

@Composable
private fun Lens(app: App, modifier: Modifier, hint: String, taken: (File) -> Unit, beside: @Composable () -> Unit) {
    val c = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (!it) app.notice("PERMISSION_DENIED", "The camera is off for this app. Allow it in Android’s settings for LinkBit.")
    }
    if (!allowed) return PermissionCard(Icons.Camera, "Allow the camera", "It is used only while this screen is open. Pictures go to your own devices and nowhere else.") { ask.launch(Manifest.permission.CAMERA) }
    var busy by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setFlashMode(ImageCapture.FLASH_MODE_AUTO).build() }
    val view = remember { PreviewView(c).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val main = ContextCompat.getMainExecutor(c)
    DisposableEffect(owner) {
        com.mdlink.app.hand.Hands.pause(true)
        val future = ProcessCameraProvider.getInstance(c)
        future.addListener({
            runCatching {
                val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
                future.get().run { unbindAll(); bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture) }
                ready = true
            }.onFailure { app.notice("CAMERA", "The camera could not start. Another app may be using it.") }
        }, main)
        onDispose { runCatching { future.get().unbindAll() }; com.mdlink.app.hand.Hands.pause(false) }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AndroidView({ view }, Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(CardRadius)))
        if (hint.isNotEmpty()) Text(hint, Modifier.padding(top = 10.dp), color = C.muted, style = Type.small)
        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            Box(Modifier.align(Alignment.Center).size(76.dp).border(4.dp, C.text, CircleShape).padding(8.dp).clip(CircleShape).background(if (busy || !ready) C.muted else C.primary)
                .clickable(enabled = ready && !busy, onClickLabel = "Take the picture", role = Role.Button) {
                    busy = true
                    fun failed() { busy = false; app.notice("CAMERA", "The picture could not be taken. Check that the phone has free space, then try again.") }
                    val f = runCatching { Captures.fresh(c, "jpg") }.getOrElse { failed(); return@clickable }
                    runCatching { capture.takePicture(ImageCapture.OutputFileOptions.Builder(f).build(), main, object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(r: ImageCapture.OutputFileResults) { busy = false; taken(f) }
                        override fun onError(e: ImageCaptureException) { f.delete(); failed() }
                    }) }.onFailure { f.delete(); failed() }
                }, Alignment.Center) { if (busy) CircularProgressIndicator(Modifier.size(28.dp), C.text) else Glyph(Icons.Camera, C.onPrimary, 26, "Take the picture") }
            Box(Modifier.align(Alignment.CenterEnd)) { beside() }
        }
    }
}

/** Shows the found page with corners to drag, then the straightened result. */
@Composable
private fun PageEditor(app: App, shot: File, modifier: Modifier, job: CaptureJob, send: String, finish: () -> Unit) {
    val photo by produceState<android.graphics.Bitmap?>(null, shot) {
        value = withContext(Dispatchers.Default) { runCatching { Captures.load(shot, 2600) }.getOrNull() }
        if (value == null) { app.notice("CAMERA", "The picture could not be read. Take it again."); job.shot = null }
    }
    var corners by remember(shot) { mutableStateOf<FloatArray?>(null) }
    var color by remember { mutableStateOf(false) }
    var cut by remember(shot) { mutableStateOf(false) }
    var saving by remember(shot) { mutableStateOf(false) }
    LaunchedEffect(photo) { photo?.let { p -> corners = withContext(Dispatchers.Default) { Captures.corners(p) } } }
    val result by produceState<android.graphics.Bitmap?>(null, cut, color, photo) {
        value = null
        val p = photo; val k = corners
        if (cut && p != null && k != null) {
            value = withContext(Dispatchers.Default) { try { Captures.page(p, k, color) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } }
            if (value == null) { app.notice("CAMERA", "The page could not be cut out. Move the corners and try again."); cut = false }
        }
    }
    fun keep(then: () -> Unit) {
        val b = result ?: return
        if (saving) return
        saving = true
        app.act({ job.shot = null; then() }) { val f = Captures.fresh(app, "jpg"); Captures.save(b, f); shot.delete(); job.pages += f }
    }
    Column(modifier) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(CardRadius)).background(C.surface), Alignment.Center) {
            val p = photo; val k = corners; val r = result
            if (cut && r != null) Image(r.asImageBitmap(), "The scanned page", Modifier.fillMaxSize().padding(14.dp), contentScale = ContentScale.Fit)
            else if (cut || p == null || k == null) CircularProgressIndicator()
            else {
                val pad = 26.dp
                val s = minOf((maxWidth - pad * 2) / p.width, (maxHeight - pad * 2) / p.height)
                val img = remember(p) { p.asImageBitmap() }
                val line = C.primary
                Box(Modifier.size(s * p.width, s * p.height)) {
                    Image(img, "Your photo", Modifier.fillMaxSize())
                    Canvas(Modifier.fillMaxSize().pointerInput(p) {
                        var held = 0
                        detectDragGestures({ o ->
                            val q = corners!!
                            held = (0..3).minBy { i -> (Offset(q[i * 2] * size.width, q[i * 2 + 1] * size.height) - o).getDistance() }
                        }) { e, d ->
                            e.consume()
                            corners = corners!!.copyOf().also {
                                it[held * 2] = (it[held * 2] + d.x / size.width).coerceIn(0f, 1f)
                                it[held * 2 + 1] = (it[held * 2 + 1] + d.y / size.height).coerceIn(0f, 1f)
                            }
                        }
                    }) {
                        val at = List(4) { Offset(k[it * 2] * size.width, k[it * 2 + 1] * size.height) }
                        val path = Path().apply { moveTo(at[0].x, at[0].y); for (i in 1..3) lineTo(at[i].x, at[i].y); close() }
                        drawPath(path, line.copy(alpha = .16f)); drawPath(path, line, style = Stroke(3.dp.toPx()))
                        for (o in at) { drawCircle(Color.White, 13.dp.toPx(), o); drawCircle(line, 9.dp.toPx(), o) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!cut) {
            Text("Drag the corners to the edges of the page.", color = C.muted, style = Type.small)
            Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuietButton("Again", Icons.RefreshCw, Modifier.weight(1f)) { shot.delete(); job.shot = null }
                MainButton("Next", Icons.Check, Modifier.weight(1f), corners != null) { cut = true }
            }
        } else {
            Choice(listOf("clean" to "Clean paper", "color" to "As photographed"), if (color) "color" else "clean") { color = it == "color" }
            Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconAction(Icons.ChevronLeft, "Corners", C.text) { cut = false }
                QuietButton("Add page", Icons.Plus, Modifier.weight(1f)) { keep {} }
                MainButton(send, Icons.Send, Modifier.weight(1f), result != null && !saving) { keep(finish) }
            }
        }
    }
}
