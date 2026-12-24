package com.mdlink.core

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Twin of native/core/src/pairing.rs, which explains the design. */
object Pairing {
    const val QR_LIFETIME_MS = 120_000L
    private val random = SecureRandom()

    fun randomHex(bytes: Int) = ByteArray(bytes).also(random::nextBytes).hex()
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.encodeToByteArray())

    /** `side` is "scanner" or "shower"; distinct labels stop proofs being reflected. */
    fun qrProof(secret: String, side: String, scannerId: String, showerId: String): String =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256"))
            doFinal("mdlink-qr-v1|$side|$scannerId|$showerId".encodeToByteArray()).hex()
        }

    fun same(a: String, b: String) = MessageDigest.isEqual(a.encodeToByteArray(), b.encodeToByteArray())
    fun commit(nonce: String) = sha("mdlink-commit-v1|$nonce").hex()

    fun sasCode(diallerId: String, listenerId: String, diallerNonce: String, listenerNonce: String): String {
        val d = sha("mdlink-sas-v1|$diallerId|$listenerId|$diallerNonce|$listenerNonce")
        val n = java.math.BigInteger(1, d.copyOf(8)).mod(java.math.BigInteger.valueOf(1_000_000)).toInt()
        return n.toString().padStart(6, '0')
    }
}

data class QrPayload(val id: String, val secret: String, val name: String, val port: Int, val hosts: List<String>) {
    fun toUri(): String {
        val n = URLEncoder.encode(name, "UTF-8").replace("+", "%20").replace("*", "%2A")
        return "mdlink://pair?v=1&id=$id&s=$secret&p=$port&h=${hosts.joinToString(",")}&n=$n"
    }

    companion object {
        private val IPV4 = Regex("""(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}""")

        fun parse(uri: String): QrPayload {
            fun bad(m: String): Nothing = throw LinkException("PAIRING_FAILED", "not a valid pairing code ($m)")
            val q = uri.trim()
            if (!q.startsWith("mdlink://pair?")) bad("wrong format")
            val p = q.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            if (p["v"] != "1") throw LinkException("VERSION", "this code comes from an incompatible version")
            fun hex(k: String, len: Int) = p[k]?.takeIf { it.length == len && it.all { c -> c in '0'..'9' || c in 'a'..'f' } } ?: bad(k)
            val hosts = p["h"].orEmpty().split(',').filter { it.isNotEmpty() }.take(16)
            // Never resolve names from a code: only literal addresses are allowed.
            if (hosts.any { !IPV4.matches(it) }) bad("address")
            val name = runCatching { java.net.URLDecoder.decode(p["n"].orEmpty().replace("+", "%2B"), "UTF-8") }.getOrDefault("")
            return QrPayload(
                hex("id", 64), hex("s", 32), name.filter { !it.isISOControl() }.take(64),
                p["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: bad("port"), hosts,
            )
        }
    }
}
