package com.mdlink.core

import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

fun fingerprint(der: ByteArray) = MessageDigest.getInstance("SHA-256").digest(der).hex()

/** This device's certificate and key. On Android the key never leaves the Keystore. */
class TlsIdentity(private val cert: X509Certificate, private val key: PrivateKey) {
    val id = fingerprint(cert.encoded)

    private val keys = object : X509ExtendedKeyManager() {
        override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf("me")
        override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = "me"
        override fun getServerAliases(t: String?, i: Array<out Principal>?) = arrayOf("me")
        override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = if (t == null || t.startsWith("EC")) "me" else null
        override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out Principal>?, e: SSLEngine?) = "me"
        override fun chooseEngineServerAlias(t: String?, i: Array<out Principal>?, e: SSLEngine?) = if (t == null || t.startsWith("EC")) "me" else null
        override fun getCertificateChain(a: String?) = arrayOf(cert)
        override fun getPrivateKey(a: String?) = key
    }

    /**
     * There is no certificate authority: devices are identified by fingerprint.
     * TLS itself still proves the peer holds the key, and [Conn] compares the
     * fingerprint with the paired devices before anything is sent or accepted.
     */
    private val trust = object : X509ExtendedTrustManager() {
        private fun check(c: Array<out X509Certificate>?) {
            if (c.isNullOrEmpty()) throw java.security.cert.CertificateException("no certificate")
        }
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = check(c)
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, s: Socket?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, s: Socket?) = check(c)
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = check(c)
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    private val context = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(keys), arrayOf(trust), null) }

    fun wrap(tcp: Socket, client: Boolean): SSLSocket {
        val host = (tcp.remoteSocketAddress as InetSocketAddress).address.hostAddress
        return (context.socketFactory.createSocket(tcp, host, tcp.port, true) as SSLSocket).apply {
            useClientMode = client
            if (!client) needClientAuth = true
            enabledProtocols = arrayOf("TLSv1.3")
        }
    }
}

class Hello(val role: Role, val device: DeviceInfo, val channel: String?)

/** One TLS connection. */
class Conn private constructor(private val socket: SSLSocket, val peerId: String) : AutoCloseable {
    val reader = FrameReader(socket.inputStream.buffered(64 shl 10))
    val writer = FrameWriter(socket.outputStream)
    val remote: InetSocketAddress = socket.remoteSocketAddress as InetSocketAddress
    val overUsb get() = remote.address.isLoopbackAddress

    fun timeout(ms: Int) { socket.soTimeout = ms }

    /** For live streams: a small send buffer, so a slow link shows at once instead of queueing old data. */
    fun live() { runCatching { socket.sendBufferSize = 256 shl 10 } }

    fun welcome(me: DeviceInfo, role: Role) {
        if (role != Role.PAIR) reader.maxJson = Wire.MAX_JSON
        writer.msg(Msg.HelloOk(Wire.VERSION, me))
    }

    fun refuse(e: LinkException) {
        runCatching { writer.msg(Msg.Error(e.code, e.message ?: e.code)) }
        close()
    }

    override fun close() { runCatching { socket.close() } }

    companion object {
        const val HANDSHAKE_MS = 10_000

        private fun secure(id: TlsIdentity, tcp: Socket, client: Boolean): Conn {
            try {
                tcp.tcpNoDelay = true
                tcp.soTimeout = HANDSHAKE_MS
                val s = id.wrap(tcp, client)
                s.startHandshake()
                return Conn(s, fingerprint(s.session.peerCertificates[0].encoded))
            } catch (e: Exception) {
                runCatching { tcp.close() }
                throw e
            }
        }

        /** `allow` checks the listener's identity. Nothing is sent before it passes. */
        fun dial(id: TlsIdentity, me: DeviceInfo, addr: InetSocketAddress, allow: (String) -> Boolean, role: Role, channel: String? = null): Pair<Conn, DeviceInfo> {
            val tcp = Socket()
            try {
                tcp.connect(addr, 4000)
            } catch (e: java.io.IOException) {
                tcp.close()
                throw LinkException("UNREACHABLE", "device is not reachable", e)
            }
            val c = secure(id, tcp, true)
            try {
                if (!allow(c.peerId)) throw LinkException("AUTH_FAILED", "device identity does not match the one that was paired")
                c.writer.msg(Msg.Hello(Wire.VERSION, Wire.MIN_VERSION, role, me, channel))
                val ok = c.reader.msg() as? Msg.HelloOk ?: throw LinkException("PROTOCOL", "expected HELLO_OK")
                if (ok.v !in Wire.MIN_VERSION..Wire.VERSION) throw LinkException("VERSION", "incompatible protocol version")
                if (ok.device.id != c.peerId) throw LinkException("AUTH_FAILED", "device identity mismatch")
                if (role != Role.PAIR) c.reader.maxJson = Wire.MAX_JSON
                return c to clean(ok.device)
            } catch (e: Exception) {
                c.close()
                throw e
            }
        }

        /** TLS and HELLO only; the caller decides on trust, then calls [welcome] or [refuse]. */
        fun accept(id: TlsIdentity, tcp: Socket): Pair<Conn, Hello> {
            val c = secure(id, tcp, false)
            try {
                val h = c.reader.msg() as? Msg.Hello ?: throw LinkException("PROTOCOL", "expected HELLO")
                if (h.minV > Wire.VERSION || h.v < Wire.MIN_VERSION) throw LinkException("VERSION", "incompatible protocol version")
                if (h.device.id != c.peerId) throw LinkException("AUTH_FAILED", "device identity mismatch")
                return c to Hello(h.role, clean(h.device), h.channel)
            } catch (e: Exception) {
                if (e is LinkException) c.refuse(e) else c.close()
                throw e
            }
        }

        /** Peer-supplied labels end up on screen; keep them short and printable. */
        private fun clean(d: DeviceInfo): DeviceInfo {
            fun f(s: String) = s.filter { !it.isISOControl() }.take(64)
            return DeviceInfo(d.id, f(d.name).ifBlank { "Unnamed device" }, if (d.kind == "phone") "phone" else "desktop", f(d.os))
        }
    }
}
