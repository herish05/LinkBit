package com.mdlink.app.screen

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import com.mdlink.app.App
import com.mdlink.app.FastWifi
import com.mdlink.app.Notifications
import com.mdlink.core.Conn
import com.mdlink.core.LinkException
import com.mdlink.core.Msg
import com.mdlink.core.codeOf
import java.nio.ByteBuffer

/**
 * Captures the screen with the user's consent, encodes H.264 in hardware and
 * writes it to the watching computer.
 *
 * Packet: u8 track (0 video, 1 audio), u8 flags (1 keyframe), u64 microseconds,
 * then Annex B video or 48 kHz stereo 16-bit little-endian PCM.
 */
class ScreenService : Service() {
    private val app get() = application as App
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    /** Null while the picture has no way to the computer; `keepLinked` then opens another. */
    @Volatile private var conn: Conn? = null
    /** When the picture being sent now was started, or 0. */
    @Volatile private var sending = 0L
    private var peer = ""
    private lateinit var params: Msg.StartScreenStream
    private var size = Point()
    @Volatile private var live = false
    private var bitrate = 0
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i == null || i.action == STOP || live) { if (i == null || i.action == STOP) finish(); return START_NOT_STICKY }
        val stop = PendingIntent.getService(this, 0, Intent(this, ScreenService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notifications.base(this, Notifications.SCREEN, "Your screen is being shown", "A paired computer can see everything on this screen.")
            .setOngoing(true).addAction(0, "Stop", stop).build()
        ServiceCompat.startForeground(this, Notifications.SCREEN_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        peer = i.getStringExtra("peer")!!
        params = Msg.StartScreenStream(i.getIntExtra("size", 1280), i.getIntExtra("fps", 60), i.getIntExtra("bitrate", 8_000_000), i.getBooleanExtra("audio", false))
        @Suppress("DEPRECATION") val consent = i.getParcelableExtra<Intent>("consent")!!
        live = true
        active = this
        thread = HandlerThread("screen").apply { start() }
        handler = Handler(thread.looper)
        handler.post {
            try { begin(consent) } catch (e: Exception) { fail(e) }
        }
        return START_NOT_STICKY
    }

    private fun tell(state: String, detail: String = "") { runCatching { app.node.value?.send(peer, Msg.ScreenState(state, detail)) } }
    private fun fail(e: Exception) {
        if (!live) return
        tell("error", e.message ?: codeOf(e))
        app.notice(codeOf(e), "Mirroring stopped: ${e.message}")
        finish()
    }

    private fun screenSize() = Point().also { @Suppress("DEPRECATION") getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }

    /** Scaled to the requested longest side; encoders want multiples of 16. */
    private fun target(): Point {
        val s = screenSize()
        val k = minOf(1f, params.maxSize.toFloat() / maxOf(s.x, s.y))
        fun f(v: Int) = ((v * k / 16).toInt() * 16).coerceAtLeast(16)
        return Point(f(s.x), f(s.y))
    }

    private fun begin(consent: Intent) {
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, consent) ?: error("Android withdrew the permission")
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() = finish() }, handler)
        val audio = params.audio && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        size = target()
        use(open(audio))
        app.screenPeer.value = peer
        startEncoder()
        // Android ends the capture when the phone locks, so do not let the screen time out.
        // The flag is deprecated in favour of window flags, but a service has no window.
        @Suppress("DEPRECATION")
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "mdlink:mirror").apply { setReferenceCounted(false); acquire() }
        FastWifi.hold("mirror", true)
        getSystemService(DisplayManager::class.java).registerDisplayListener(rotation, handler)
        if (audio) startAudio(p)
        Thread({ keepLinked(audio) }, "screen-link").start()
    }

    private fun open(audio: Boolean) = app.node.value!!.openScreen(peer, Msg.ScreenStream(size.x, size.y, "h264", audio))

    private fun use(c: Conn) {
        c.timeout(0)
        conn = c
        // The computer never writes here, so this read ends exactly when the connection does.
        Thread({ runCatching { c.reader.next() }; lost(c) }, "screen-watch").start()
    }

    private fun lost(c: Conn) {
        if (conn === c) conn = null
        // Closing can wait for a blocked write, so never do it on the caller's thread.
        app.node.value?.let { n -> n.spawn { n.release(c) } }
    }

    /**
     * Android asks for consent again if the capture ends, so a pulled cable or a Wi-Fi
     * gap must not end it: carry on over whichever link works, and prefer the cable.
     */
    private fun keepLinked(audio: Boolean) {
        var gone = 0L
        var nextUsb = 0L
        while (live) {
            Thread.sleep(250)
            // Normally the listener already did this; a missed rotation would leave a tiny picture.
            handler.post { if (live && target() != size) restart() }
            val n = app.node.value ?: continue
            val now = System.nanoTime()
            val c = conn
            if (c != null) {
                gone = 0
                val s = sending
                if (s != 0L && now - s > 4_000_000_000) { lost(c); continue }
                if (c.overUsb || now < nextUsb || !n.overUsb(peer)) continue
                nextUsb = now + 5_000_000_000
            } else {
                if (gone == 0L) gone = now
                if (now - gone > 10_000_000_000) return fail(LinkException("CONNECTION_LOST", "the connection to the computer was lost"))
            }
            val k = try { open(audio) } catch (e: Exception) { continue }
            if (!live) { n.release(k); return }
            use(k)
            c?.let(::lost)
        }
    }

    /** False when the packet could not be sent. */
    private fun put(c: Conn, b: ByteArray, n: Int) = try { c.writer.run { data(b, n); flush() }; true } catch (e: Exception) { lost(c); false }

    private val rotation = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (live && target() != size) restart() }
    }

    /** New resolution: a fresh encoder on the same projection. The decoder follows the new stream header. */
    private fun restart() = try { size = target(); startEncoder() } catch (e: Exception) { fail(e) }

    private fun startEncoder() {
        val old = codec
        bitrate = params.bitrate
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.x, size.y).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, params.fps)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, params.fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // Without this a still screen sends nothing and quality never settles.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        c.start()
        codec = c
        val d = display
        if (d == null) {
            display = projection!!.createVirtualDisplay("mdlink", size.x, size.y, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler)
        } else {
            // Android 14 allows one virtual display per consent, so resize it instead of making another.
            // The surface goes first: Android fits the picture to the surface when the size changes and
            // not when the surface does, so the other order can leave a tiny picture in the new frame.
            d.surface = surface
            d.resize(size.x, size.y, resources.displayMetrics.densityDpi)
        }
        old?.let { runCatching { it.stop() }; it.release() }
        Thread({ drain(c) }, "screen-encoder").start()
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var buf = ByteArray(256 shl 10)
        var slow = 0.0
        var adjusted = System.nanoTime()
        var header = ByteArray(0)
        var to: Conn? = null
        var waitKey = true
        try {
            while (live && codec === c) {
                val i = c.dequeueOutputBuffer(info, 100_000)
                if (i < 0) continue
                val b = c.getOutputBuffer(i)!!
                b.position(info.offset); b.limit(info.offset + info.size)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    header = ByteArray(info.size).also(b::get)
                    c.releaseOutputBuffer(i, false)
                    continue
                }
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val k = conn
                if (k !== to) { to = k; slow = 0.0; waitKey = true; if (k != null && !key) requestKey(c) }
                // After a gap the computer can only continue from a whole picture.
                if (k == null || (waitKey && !key)) { c.releaseOutputBuffer(i, false); continue }
                waitKey = false
                // Some encoders ignore PREPEND_HEADER; a joining decoder needs SPS and PPS.
                val lead = if (key && info.size > 4 && (b.get(b.position() + if (b.get(b.position() + 2).toInt() == 1) 3 else 4).toInt() and 0x1f) != 7) header else ByteArray(0)
                val n = 10 + lead.size + info.size
                if (buf.size < n) buf = ByteArray(n * 2)
                buf[0] = 0
                buf[1] = if (key) 1 else 0
                ByteBuffer.wrap(buf, 2, 8).putLong(info.presentationTimeUs)
                lead.copyInto(buf, 10)
                b.get(buf, 10 + lead.size, info.size)
                c.releaseOutputBuffer(i, false)
                val t = System.nanoTime()
                sending = t
                val sent = put(k, buf, n)
                sending = 0
                if (!sent) continue
                // Blocking writes mean the link is full: lower the bitrate, and recover slowly.
                slow = slow * 0.9 + (System.nanoTime() - t) / 1e6 * 0.1
                if (System.nanoTime() - adjusted > 1_000_000_000) {
                    adjusted = System.nanoTime()
                    val next = when {
                        slow > 500.0 / params.fps -> (bitrate * 0.7).toInt().coerceAtLeast(500_000)
                        slow < 100.0 / params.fps -> (bitrate * 1.1).toInt().coerceAtMost(params.bitrate)
                        else -> bitrate
                    }
                    if (next != bitrate) { bitrate = next; c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, next) }) }
                }
            }
        } catch (e: Exception) {
            // Replacing the encoder on rotation also lands here.
            if (live && codec === c) finish()
        }
    }

    private fun startAudio(p: MediaProjection) {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val rec = try {
            AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt).setBufferSizeInBytes(48_000 * 4 / 10).build()
        } catch (e: SecurityException) { return }
        Thread({
            val b = ByteArray(10 + 3840) // 20 ms
            b[0] = 1
            try {
                rec.startRecording()
                while (live) {
                    val n = rec.read(b, 10, 3840)
                    if (n <= 0) break
                    ByteBuffer.wrap(b, 2, 8).putLong(System.nanoTime() / 1000)
                    conn?.let { put(it, b, 10 + n) }
                }
            } catch (_: Exception) {
            } finally { rec.release() }
        }, "screen-audio").start()
    }

    @Synchronized private fun finish() {
        if (!live) { stopSelf(); return }
        live = false
        active = null
        app.screenPeer.value = null
        runCatching { awake?.release() }
        FastWifi.hold("mirror", false)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(rotation)
        val c = codec; codec = null
        runCatching { display?.release() }
        runCatching { c?.stop() }; runCatching { c?.release() }
        runCatching { projection?.stop() }
        val k = conn; conn = null
        // The computer waits for a lost picture to return, so say that this is the end before hanging up.
        app.node.value?.let { n -> n.spawn { tell("stopped"); k?.let(n::release) } }
        thread.quitSafely()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { finish() }

    companion object {
        private const val STOP = "stop"
        @Volatile private var active: ScreenService? = null

        fun start(c: Context, peer: String, p: Msg.StartScreenStream, consent: Intent) = c.startForegroundService(
            Intent(c, ScreenService::class.java).putExtra("peer", peer).putExtra("size", p.maxSize).putExtra("fps", p.fps)
                .putExtra("bitrate", p.bitrate).putExtra("audio", p.audio).putExtra("consent", consent),
        )
        fun stop(@Suppress("UNUSED_PARAMETER") c: Context) { active?.finish() }
        private fun requestKey(c: MediaCodec) { runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } }
        fun keyframe() { active?.codec?.let(::requestKey) }
        fun reconfigure(m: Msg.StartScreenStream) {
            active?.run { handler.post { m.copy(audio = params.audio).let { if (live && it != params) { params = it; restart() } } } }
        }
    }
}
