package com.mdlink.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.mdlink.core.DeviceInfo
import com.mdlink.core.Node
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** mDNS through Android's NSD. Results only say where to dial; certificates decide trust. */
class Discovery(c: Context, private val node: Node) {
    private val nsd = c.getSystemService(NsdManager::class.java)
    private val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    private val ids = ConcurrentHashMap<String, String>()

    suspend fun run() {
        val me = node.host.me()
        val info = NsdServiceInfo().apply {
            serviceName = me.id.take(16)
            serviceType = TYPE
            port = node.port
            setAttribute("id", me.id); setAttribute("name", me.name); setAttribute("kind", me.kind); setAttribute("os", me.os)
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) {}
            override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
        }) }
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) { if (!s.serviceName.startsWith(me.id.take(16))) found.trySend(s) }
            override fun onServiceLost(s: NsdServiceInfo) { ids.remove(s.serviceName)?.let(node::nearbyDown) }
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { App.self.notice("DISCOVERY", "Nearby devices cannot be found on this network. Pair with a QR code instead.") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        })
        // Older Android versions resolve only one service at a time.
        for (s in found) repeat(3) {
            val r = withTimeoutOrNull(5000) { resolve(s) } ?: return@repeat
            fun attr(k: String) = r.attributes[k]?.decodeToString()?.filter { !it.isISOControl() }?.take(64).orEmpty()
            val id = attr("id")
            @Suppress("DEPRECATION") val host = r.host as? Inet4Address
            if (host != null && id.length == 64) {
                ids[s.serviceName] = id
                node.nearbyUp(DeviceInfo(id, attr("name").ifBlank { "Unnamed device" }, attr("kind"), attr("os")), listOf(InetSocketAddress(host, r.port)))
            }
            return@repeat
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(s: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { k ->
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, e: Int) { if (k.isActive) k.resume(null) }
            override fun onServiceResolved(i: NsdServiceInfo) { if (k.isActive) k.resume(i) }
        })
    }

    private companion object { const val TYPE = "_mdlink._tcp." }
}
