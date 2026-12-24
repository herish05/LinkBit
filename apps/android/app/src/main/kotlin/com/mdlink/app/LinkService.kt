package com.mdlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mdlink.core.State
import com.mdlink.core.TransferView

object Notifications {
    private const val STATUS = "status"
    private const val ASK = "ask"
    const val SCREEN = "screen"
    const val STATUS_ID = 1
    const val SCREEN_ID = 2
    private const val SCREEN_ASK_ID = 3
    private const val PAIR_ID = 4
    private const val RING_ID = 5
    private const val LINK_ID = 6
    private const val CAPTURE_ID = 7
    const val HAND_ID = 8
    private const val FIND = "find"
    private const val HAND = "hand"

    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java)

    fun createChannels(c: Context) = nm(c).createNotificationChannels(listOf(
        NotificationChannel(STATUS, "Connection and transfers", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(ASK, "Requests from paired devices", NotificationManager.IMPORTANCE_HIGH),
        // Silent, because the phone is already ringing.
        NotificationChannel(FIND, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
        NotificationChannel(HAND, "Hand gestures", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(SCREEN, "Screen mirroring", NotificationManager.IMPORTANCE_LOW),
    ))

    private fun activity(c: Context, screen: String) = PendingIntent.getActivity(
        c, screen.hashCode(), Intent(c, MainActivity::class.java).putExtra("open", screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    private fun command(c: Context, action: String, id: String) = PendingIntent.getService(
        c, (action + id).hashCode(), Intent(c, LinkService::class.java).setAction(action).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE,
    )
    fun base(c: Context, channel: String, title: String, text: String): NotificationCompat.Builder =
        NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setColor(0xFFFF7A33.toInt()).setContentIntent(activity(c, "home"))

    fun status(c: App): Notification {
        val active = c.transfers.value.filter { it.state == State.ACTIVE }
        val on = c.devices.value.filter { it.connected }
        val b = if (active.isNotEmpty()) {
            val t = active.first()
            base(c, STATUS, if (t.outgoing) "Sending ${t.name}" else "Receiving ${t.name}", "${bytes(t.done)} of ${bytes(t.total)} at ${speed(t.bps)}")
                .setProgress(1000, if (t.total == 0L) 0 else (t.done * 1000 / t.total).toInt(), false)
        } else base(c, STATUS, if (on.isEmpty()) "Ready to connect" else "Connected to ${on.joinToString { it.name }}", "Tap to share, mirror or browse")
        return b.setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).build()
    }

    private fun post(c: Context, id: Int, n: Notification) { runCatching { nm(c).notify(id, n) } }

    fun incoming(c: Context, t: TransferView) = post(c, t.id.hashCode(),
        base(c, ASK, "${t.peerName} wants to send ${if (t.files == 1) t.name else "${t.files} files"}", bytes(t.total)).setAutoCancel(true)
            .setContentIntent(activity(c, "transfers"))
            .addAction(0, "Accept", command(c, LinkService.ACCEPT, t.id)).addAction(0, "Decline", command(c, LinkService.DECLINE, t.id)).build())
    fun cancel(c: Context, id: String) = nm(c).cancel(id.hashCode())

    fun screenRequest(c: Context, name: String) = post(c, SCREEN_ASK_ID,
        base(c, ASK, "$name wants to show this screen", "Tap to review. Nothing is shared until you allow it.").setAutoCancel(true).build())
    fun cancelScreenRequest(c: Context) = nm(c).cancel(SCREEN_ASK_ID)

    fun capture(c: Context, name: String, scan: Boolean) = post(c, CAPTURE_ID,
        base(c, ASK, if (scan) "$name wants a scan" else "$name wants a photo", "Tap to open the camera.").setAutoCancel(true).setContentIntent(activity(c, "capture")).build())
    fun cancelCapture(c: Context) = nm(c).cancel(CAPTURE_ID)

    fun ringing(c: Context, name: String) {
        val stop = command(c, LinkService.QUIET, "")
        post(c, RING_ID, base(c, FIND, "Here I am!", "$name is looking for this phone.").setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM).setContentIntent(stop).addAction(0, "Stop ringing", stop).build())
    }
    fun cancelRinging(c: Context) = nm(c).cancel(RING_ID)

    fun hand(c: Context): Notification = base(c, HAND, "Hand gestures are on", "The front camera looks for your hand while the phone is unlocked.").setOngoing(true).setShowWhen(false)
        .setContentIntent(activity(c, "hand"))
        .addAction(0, "Turn off", PendingIntent.getService(c, HAND_ID, Intent(c, com.mdlink.app.hand.HandService::class.java).setAction(com.mdlink.app.hand.HandService.OFF), PendingIntent.FLAG_IMMUTABLE)).build()

    fun link(c: Context, name: String, url: String) = post(c, LINK_ID, base(c, ASK, "Open link from $name", url).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(c, LINK_ID, linkIntent(url), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())

    fun pairing(c: Context, name: String) = post(c, PAIR_ID, base(c, ASK, "$name wants to pair", "Tap to compare the code.").setAutoCancel(true).build())
}

/** Keeps the connection alive while the app is in the background. */
class LinkService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val app = application as App
        running = this
        runCatching {
            ServiceCompat.startForeground(this, Notifications.STATUS_ID, Notifications.status(app), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (i?.action == QUIET) Ringer.stop(app)
        else i?.getStringExtra("id")?.let { id ->
            Notifications.cancel(this, id)
            app.act { it.transfers.answer(id, i.action == ACCEPT) }
        }
        return START_STICKY
    }

    private fun refresh(app: App) {
        getSystemService(NotificationManager::class.java).notify(Notifications.STATUS_ID, Notifications.status(app))
        // The CPU may sleep between transfers, but not during one.
        val busy = app.transfers.value.any { it.state == State.ACTIVE }
        FastWifi.hold("transfer", busy)
        if (busy && awake == null) awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mdlink:transfer").apply { acquire(6 * 3600_000L) }
        if (!busy) { awake?.let { if (it.isHeld) it.release() }; awake = null }
    }

    override fun onTaskRemoved(rootIntent: Intent?) { if (!(application as App).prefs.value.background) stopSelf() }
    override fun onDestroy() { running = null; FastWifi.hold("transfer", false); awake?.let { if (it.isHeld) it.release() } }

    companion object {
        const val ACCEPT = "accept"
        const val DECLINE = "decline"
        const val QUIET = "quiet"
        @Volatile private var running: LinkService? = null
        private var last = 0L

        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, LinkService::class.java)) } }

        /** Android drops notification updates that arrive faster than a few per second. */
        fun update(app: App) {
            val s = running ?: return
            val now = System.currentTimeMillis()
            val busy = app.transfers.value.any { it.state == State.ACTIVE }
            synchronized(this) { if (busy && now - last < 700) return; last = now }
            s.refresh(app)
        }
    }
}

fun bytes(n: Long): String {
    if (n < 1000) return "$n B"
    var v = n / 1000.0
    for (u in listOf("KB", "MB", "GB")) { if (v < 1000) return if (v < 10) "%.1f %s".format(v, u) else "%.0f %s".format(v, u); v /= 1000 }
    return "%.2f TB".format(v)
}
fun speed(bps: Double) = "${bytes(bps.toLong())}/s"
