package com.mdlink.app.hand

import android.Manifest
import android.app.KeyguardManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.mdlink.app.App
import com.mdlink.app.Notifications
import com.mdlink.core.Gestures
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Watches the front camera for a hand. Android allows a background app the camera only through
 * a visible service that was started while the app was open. The camera itself is on only while
 * it is needed and the phone is unlocked.
 */
class HandService : Service(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var camera: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    /** Used only on [worker]. */
    private var eye: Eye? = null
    private var gestures = Gestures()
    private var next = 0L
    private var full = 0L
    private var before = IntArray(0)

    private val tick = object : Runnable { override fun run() { main.removeCallbacks(this); check(); main.postDelayed(this, 1000) } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); registry.currentState = Lifecycle.State.RESUMED }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == OFF) {
            val app = application as App
            app.scope.launch { app.prefStore.save(app.prefs.value.copy(hand = false)) }
            stopSelf(); return START_NOT_STICKY
        }
        // After a restart by Android the camera would not be allowed, so opening the app starts it again.
        val ok = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && runCatching {
            ServiceCompat.startForeground(this, Notifications.HAND_ID, Notifications.hand(this), if (android.os.Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
        }.isSuccess
        if (!ok) { stopSelf(); return START_NOT_STICKY }
        self = this
        tick.run()
        return START_NOT_STICKY
    }

    private fun check() {
        val awake = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (awake && Hands.needed()) open() else close()
        analysis?.targetRotation = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    }

    private fun open() {
        if (analysis != null) return
        val a = ImageAnalysis.Builder().setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        a.setAnalyzer(worker) { p -> p.use { runCatching { read(it) }.onFailure { e -> android.util.Log.w("LinkBit", "hand", e) } } }
        analysis = a
        worker.execute { gestures = Gestures(); next = 0 }
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            if (analysis !== a) return@addListener
            runCatching { camera = f.get().also { it.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, a) } }.onFailure { analysis = null }
        }, mainExecutor)
    }

    private fun close() {
        val a = analysis ?: return
        analysis = null
        a.clearAnalyzer()
        // Only ours: the capture screen may be using the other camera.
        runCatching { camera?.unbind(a) }
        Hands.view.value = HandView()
    }

    private fun read(p: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (now < next) return
        val b = p.planes[0]
        val f = Frame(p.width, p.height, b.rowStride, p.imageInfo.rotationDegrees, b.buffer)
        val e = eye ?: Eye(this).also { eye = it }
        // While nothing moves there is nothing to find. This saves the battery.
        val small = IntArray(24 * 18) { k -> f.bytes[k / 24 * f.h / 18 * f.stride + k % 24 * f.w / 24 * 4 + 1].toInt() and 255 }
        val still = before.size == small.size && small.indices.sumOf { abs(small[it] - before[it]) } < 3 * small.size
        // Compared with the last one that was read, or a slow hand would never seem to move.
        val found = if (still && !e.following && now < full) null else { before = small; full = now + if (Hands.holding()) 300 else 1000; e.look(f) }
        val at = found?.at
        next = now + if (at != null || Hands.holding()) 30 else 100
        val (w, h) = f.upright
        val seen = found?.let { Gestures.seen(it.at, it.reach, w) }
        val pose = seen?.pose
        // Numbers only, and only after: adb shell setprop log.tag.LinkBitHand DEBUG
        if (Log.isLoggable("LinkBitHand", Log.DEBUG)) Log.d("LinkBitHand", if (found == null) (if (still) "still" else "none") else "$pose size=%.2f at %.2f,%.2f reach=%s".format(seen!!.size, seen.x, seen.y, found.reach.joinToString { "%.2f".format(it) }))
        Hands.view.value = HandView(pose, at?.let { FloatArray(42) { i -> if (i % 2 == 0) 1 - it[i] / w else it[i] / h } }, h.toFloat() / w)
        // The computer may hold something soon. Until then the hand is only followed.
        if (Hands.warm()) return
        // In practice a grab can be dropped again, so the whole movement can be tried.
        val holding = if (Hands.practice.value != null) Hands.practice.value == "held" else Hands.holding()
        val g = gestures.step(now, seen, holding, Hands.more())
        if (g != null) { if (Log.isLoggable("LinkBitHand", Log.DEBUG)) Log.d("LinkBitHand", "did $g"); main.post { Hands.act(g) } }
        // Seen before anything happens, so it is clear that the hand is followed.
        else if (seen != null && Hands.practice.value == null && (Hands.holding() || gestures.ready(now))) {
            HandMessage.follow(Gestures.curl(found.reach), seen.size > Gestures.CLOSE)
            if (!Hands.holding()) Hands.ready()
        }
    }

    override fun onDestroy() {
        if (self === this) self = null
        main.removeCallbacks(tick)
        close()
        registry.currentState = Lifecycle.State.DESTROYED
        worker.execute { eye?.close(); eye = null }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val OFF = "off"
        @Volatile private var self: HandService? = null
        val running get() = self != null
        /** Looks at once whether the camera is needed, instead of within a second. */
        fun wake() { self?.run { main.post(tick) } }
        fun start(c: Context) {
            if (c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) runCatching { c.startForegroundService(Intent(c, HandService::class.java)) }
        }
    }
}
