package com.mdlink.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.Build
import com.mdlink.core.Msg
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** "Find my phone": the alarm sound at full volume, also when the phone is on silent. */
object Ringer {
    private const val LIMIT_MS = 60_000L
    /** The computer that is looking for this phone. */
    val by = MutableStateFlow<String?>(null)
    private var sound: AutoCloseable? = null
    private var volume = -1
    private var limit: Job? = null

    @Synchronized fun start(app: App, peer: String) {
        if (by.value != null) return tell(app, peer, true)
        val audio = app.getSystemService(AudioManager::class.java)
        runCatching {
            volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
        sound = play(app)
        runCatching {
            val wave = VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0)
            val v = app.getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(wave, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            else @Suppress("DEPRECATION") v.vibrate(wave, ALARM)
        }
        by.value = peer
        Notifications.ringing(app, app.dao.device(peer)?.let { it.alias ?: it.name } ?: "Your computer")
        limit = app.scope.launch { delay(LIMIT_MS); stop(app) }
        tell(app, peer, true)
    }

    @Synchronized fun stop(app: App) {
        val peer = by.value ?: return
        by.value = null
        runCatching { sound?.close() }; sound = null
        runCatching { app.getSystemService(Vibrator::class.java).cancel() }
        if (volume >= 0) runCatching { app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, volume, 0) }
        volume = -1
        Notifications.cancelRinging(app)
        tell(app, peer, false)
        limit?.cancel(); limit = null
    }

    private fun tell(app: App, peer: String, on: Boolean) { app.scope.launch { runCatching { app.node.value?.send(peer, Msg.Ring(on)) } } }

    private val ALARM = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** The user's alarm sound, or a plain tone when it is missing or not readable. */
    private fun play(c: Context): AutoCloseable? {
        for (type in listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE)) {
            val uri = RingtoneManager.getDefaultUri(type) ?: continue
            val p = MediaPlayer()
            try {
                p.setAudioAttributes(ALARM); p.setDataSource(c, uri); p.isLooping = true; p.prepare(); p.start()
                return AutoCloseable { p.release() }
            } catch (_: Exception) { p.release() }
        }
        return runCatching {
            val t = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            t.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD)
            AutoCloseable { t.release() }
        }.getOrNull()
    }
}
