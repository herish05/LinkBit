package com.mdlink.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Quick Settings tile: sends the copied text or picture to the computer from inside any app. */
class ClipTile : TileService() {
    override fun onClick() {
        val i = Intent(this, ClipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}

/** Android lets only the focused app read the clipboard, so this takes the focus for a moment, without showing anything. */
class ClipActivity : ComponentActivity() {
    private var done = false
    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (!focus || done) return
        done = true
        val app = application as App
        val text = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val picture = getSystemService(ClipboardManager::class.java).primaryClip?.description?.hasMimeType("image/*") == true
        if (text.isNullOrEmpty() && !picture) { say(app, "The clipboard is empty."); return finish() }
        app.scope.launch {
            // Read before this activity ends: the permission for the picture ends with it.
            val image = if (picture) ClipPictures.get(this@ClipActivity) else null
            runOnUiThread { finish() }
            if (picture && image == null) {
                launch(kotlinx.coroutines.Dispatchers.Main) { say(app, "This picture cannot be read.") }
                return@launch
            }
            // The tile can start the app, so give it time to connect.
            val n = withTimeoutOrNull(10_000) { app.node.filterNotNull().first() }
            val to = withTimeoutOrNull(8_000) { app.devices.first { l -> l.any { it.connected } } }?.filter { it.connected }.orEmpty()
            val sent = to.filter { d -> runCatching { if (image != null) n!!.sendPicture(d.row.id, image) else n!!.sendClipboard(d.row.id, text!!) }.isSuccess }
            launch(kotlinx.coroutines.Dispatchers.Main) { say(app, if (sent.isEmpty()) "No computer is connected." else "Copied to ${sent.joinToString { it.name }}.") }
        }
    }
    private fun say(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()
}

/** Connects again after a restart of the phone or an update of this app, without opening it. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = c.applicationContext as App
        val hold = goAsync()
        app.scope.launch {
            try { if (app.prefStore.flow.first().background && app.readyDao().devices().isNotEmpty()) LinkService.start(app) } finally { hold.finish() }
        }
    }
}
