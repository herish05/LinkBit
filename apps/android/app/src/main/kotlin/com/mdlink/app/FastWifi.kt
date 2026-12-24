package com.mdlink.app

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper

/**
 * Asks Android not to let the Wi-Fi radio nap between packets, which otherwise
 * adds up to a few hundred milliseconds. Costs battery, so it is held only
 * while there is a reason.
 */
object FastWifi {
    private val reasons = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val mediaOver = Runnable { hold("media", false) }
    private val locks by lazy {
        val m = App.self.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // Low latency works from Android 10 while the screen is on. Older versions of
        // Android also honour the second one with the screen off; newer ones treat both alike.
        @Suppress("DEPRECATION")
        listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            .map { m.createWifiLock(it, "mdlink:$it").apply { setReferenceCounted(false) } }
    }

    @Synchronized fun hold(reason: String, on: Boolean) {
        val before = reasons.isEmpty()
        if (on) reasons += reason else reasons -= reason
        if (before == reasons.isEmpty()) return
        runCatching { locks.forEach { if (reasons.isEmpty()) it.release() else it.acquire() } }
    }

    /** A player asks for pieces now and then, so keep going a little after each one. */
    fun media() {
        hold("media", true)
        main.removeCallbacks(mediaOver)
        main.postDelayed(mediaOver, 20_000)
    }
}
