package com.mdlink.app

import android.app.ActivityOptions
import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.os.BundleCompat
import com.mdlink.core.Msg
import com.mdlink.core.Note
import com.mdlink.core.NoteAction
import com.mdlink.core.NowPlaying
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Shows this phone's notifications and playing media on paired computers.
 * Android starts it once the user turns on notification access for this app.
 */
class NoteService : NotificationListenerService() {
    private val app get() = application as App
    /** One thread, so a computer sees changes in the order they happened. */
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** What each notification last said. Apps post the same content again and again. */
    private val said = HashMap<String, Int>()
    private var peers = emptySet<String>()

    // ---- lifecycle ----

    override fun onListenerConnected() {
        active = this
        val m = getSystemService(MediaSessionManager::class.java)
        val me = ComponentName(this, NoteService::class.java)
        runCatching { m.addOnActiveSessionsChangedListener(sessions, me, main); follow(m.getActiveSessions(me)) }
        connected(app.devices.value.filter { it.connected }.map { it.row.id }.toSet())
    }
    override fun onListenerDisconnected() {
        stop()
        // Android drops the binding now and then, for example after an update of this app.
        if (allowed(this)) requestRebind(ComponentName(this, NoteService::class.java))
    }
    override fun onDestroy() { stop(); worker.shutdown(); super.onDestroy() }
    private fun stop() {
        if (active === this) active = null
        runCatching { getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(sessions) }
        follow(emptyList())
        peers = emptySet()
    }

    /** Called whenever devices change. A computer that just connected gets the whole picture. */
    fun connected(now: Set<String>) = main.post {
        val new = now - peers
        peers = now
        if (new.isEmpty()) return@post
        val list = if (app.prefs.value.notes) runCatching { activeNotifications.toList() }.getOrDefault(emptyList()).sortedBy { it.postTime } else emptyList()
        worker.execute {
            tell(new, Msg.NotificationGone(""))
            for (s in list) describe(s)?.let { said[s.key] = print(it); tell(new, Msg.Notification(it.copy(silent = true))) }
        }
        sendMedia(new)
    }.let {}

    private fun tell(to: Set<String>, m: Msg) { for (p in to) runCatching { app.node.value?.send(p, m) } }
    private fun print(n: Note) = listOf(n.title, n.text, n.actions, n.call).hashCode()

    // ---- notifications ----

    override fun onNotificationPosted(s: StatusBarNotification) {
        if (!app.prefs.value.notes) return
        val to = peers
        val quiet = s.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        val r = Ranking()
        val low = currentRanking?.getRanking(s.key, r) == true && (r.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT || !r.matchesInterruptionFilter())
        worker.execute {
            val n = describe(s) ?: return@execute
            val now = print(n); val before = said.put(s.key, now)
            if (before == now || to.isEmpty()) return@execute
            tell(to, Msg.Notification(n.copy(silent = !n.call && (low || (before != null && quiet)))))
        }
    }

    override fun onNotificationRemoved(s: StatusBarNotification) {
        val to = peers
        worker.execute { if (said.remove(s.key) != null) tell(to, Msg.NotificationGone(s.key)) }
    }

    /** null for things that are not news: our own, group headers, media players, and permanent status lines. */
    private fun describe(s: StatusBarNotification): Note? {
        val n = s.notification; val e = n.extras
        val call = n.category == Notification.CATEGORY_CALL
        if (s.packageName == packageName || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.flags and Notification.FLAG_LOCAL_ONLY != 0) return null
        if (n.category == Notification.CATEGORY_TRANSPORT || e.containsKey(Notification.EXTRA_MEDIA_SESSION)) return null
        if (!call && (s.isOngoing || n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)) return null
        val last = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages?.lastOrNull()
        val title = (e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()
        val text = (last?.text?.let { t -> last.person?.name?.takeIf { it.toString() != title }?.let { "$it: $t" } ?: t }
            ?: e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val info = BundleCompat.getParcelable(e, "android.appInfo", ApplicationInfo::class.java)
            ?: runCatching { packageManager.getApplicationInfo(s.packageName, 0) }.getOrNull()
        val name = info?.let { runCatching { it.loadLabel(packageManager).toString() }.getOrNull() } ?: s.packageName
        val picture = runCatching { n.getLargeIcon()?.loadDrawable(this) ?: info?.loadIcon(packageManager) }.getOrNull()
        return Note(
            s.key, name.take(80), s.packageName, title.take(300), text.take(4000), s.postTime, picture?.let { encode(it, 72, Bitmap.CompressFormat.PNG) },
            n.actions.orEmpty().take(4).filter { !it.title.isNullOrBlank() }.map { NoteAction(it.title.toString().take(40), reply(it) != null) }, call,
        )
    }

    private fun reply(a: Notification.Action) = a.remoteInputs?.firstOrNull { it.allowFreeFormInput }

    private fun encode(d: Drawable, size: Int, f: Bitmap.CompressFormat) = runCatching {
        Base64.encodeToString(ByteArrayOutputStream().also { d.toBitmap(size, size).compress(f, 85, it) }.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    fun act(m: Msg.NotificationAct) {
        if (!app.prefs.value.notes) return
        if (m.action < 0) return cancelNotification(m.id)
        val a = activeNotifications.firstOrNull { it.key == m.id }?.notification?.actions?.filter { !it.title.isNullOrBlank() }?.getOrNull(m.action) ?: return
        val i = Intent()
        reply(a)?.let {
            if (m.text.isBlank()) return
            RemoteInput.addResultsToIntent(a.remoteInputs, i, Bundle().apply { putCharSequence(it.resultKey, m.text) })
        }
        val opt = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
        runCatching { a.actionIntent.send(this, 0, i, null, null, null, opt) }
    }

    // ---- media ----

    private var players = emptyList<MediaController>()
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { follow(it.orEmpty()) }
    private val watch = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = later()
        override fun onMetadataChanged(m: MediaMetadata?) = later()
        override fun onSessionDestroyed() = later()
    }
    private val changed = Runnable { sendMedia(peers) }
    /** Players report several changes for one tap. */
    private fun later() { main.removeCallbacks(changed); main.postDelayed(changed, 150) }

    private fun follow(list: List<MediaController>) {
        players.forEach { it.unregisterCallback(watch) }
        players = list.filter { it.packageName != packageName }
        players.forEach { it.registerCallback(watch, main) }
        later()
    }
    private fun player() = players.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING || it.playbackState?.state == PlaybackState.STATE_BUFFERING }
        ?: players.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }

    private fun sendMedia(to: Set<String>) {
        if (to.isEmpty()) return
        val c = player().takeIf { app.prefs.value.notes }
        val s = c?.playbackState; val d = c?.metadata
        if (c == null || s == null || d == null) return worker.execute { tell(to, Msg.Playing(null)) }
        val on = s.state != PlaybackState.STATE_PAUSED
        val at = s.position + if (on && s.lastPositionUpdateTime > 0) ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else 0
        worker.execute {
            val art = (d.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: d.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
                ?.let { b -> runCatching { encode(android.graphics.drawable.BitmapDrawable(resources, b), 160, Bitmap.CompressFormat.JPEG) }.getOrNull() }
            val name = runCatching { packageManager.getApplicationInfo(c.packageName, 0).loadLabel(packageManager).toString() }.getOrDefault(c.packageName)
            tell(to, Msg.Playing(NowPlaying(
                name, (d.getString(MediaMetadata.METADATA_KEY_TITLE) ?: d.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)).orEmpty().take(200),
                (d.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: d.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty().take(200),
                on, at.coerceAtLeast(0), d.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0), art,
            )))
        }
    }

    fun control(m: Msg.MediaControl) = main.post {
        val t = player()?.transportControls ?: return@post
        when (m.action) {
            "play" -> t.play()
            "pause" -> t.pause()
            "next" -> t.skipToNext()
            "previous" -> t.skipToPrevious()
            "seek" -> t.seekTo(m.positionMs.coerceAtLeast(0))
        }
    }.let {}

    /** After the setting changed. */
    fun restart() { val p = peers; peers = emptySet(); connected(p) }

    companion object {
        @Volatile var active: NoteService? = null
            private set
        fun allowed(c: Context) = c.packageName in NotificationManagerCompat.getEnabledListenerPackages(c)
    }
}
