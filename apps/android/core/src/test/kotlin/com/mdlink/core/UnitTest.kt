package com.mdlink.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.*

class UnitTest {
    private val vectors = Wire.json.parseToJsonElement(File(System.getProperty("repo"), "packages/protocol/vectors.json").readText()).jsonObject

    @Test fun sharedMessageVectors() {
        for (v in vectors["messages"]!!.jsonArray) {
            val m = Wire.json.decodeFromJsonElement(Msg.serializer(), v)
            assertNotEquals<Msg>(Msg.Unknown, m, "$v")
            // Fields we add with their default value are harmless to the peer.
            val back = Wire.json.encodeToJsonElement(Msg.serializer(), m) as JsonObject
            for ((k, x) in v.jsonObject) assertEquals(x, back[k], "$v / $k")
        }
    }

    @Test fun sharedCryptoVectors() {
        val c = vectors["crypto"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        fun s(k: String) = c.getValue(k)
        assertEquals(s("qr_scanner"), Pairing.qrProof(s("secret"), "scanner", s("a"), s("b")))
        assertEquals(s("qr_shower"), Pairing.qrProof(s("secret"), "shower", s("a"), s("b")))
        assertEquals(s("commit_a"), Pairing.commit(s("nonce_a")))
        assertEquals(s("sas"), Pairing.sasCode(s("a"), s("b"), s("nonce_a"), s("nonce_b")))
    }

    @Test fun framesRejectHostileInput() {
        val bads = listOf(byteArrayOf(1, -1, -1, -1, -1), byteArrayOf(2, 0x7f, 0, 0, 0), byteArrayOf(9, 0, 0, 0, 1))
        for (b in bads) assertEquals("PROTOCOL", assertFailsWith<LinkException> { FrameReader(ByteArrayInputStream(b)).next() }.code)
        val o = ByteArrayOutputStream()
        val json = """{"type":"FROM_THE_FUTURE","x":[1]}""".encodeToByteArray()
        o.write(byteArrayOf(1, 0, 0, 0, json.size.toByte())); o.write(json)
        assertEquals<Msg>(Msg.Unknown, FrameReader(ByteArrayInputStream(o.toByteArray())).msg())
    }

    @Test fun qrCodes() {
        val p = QrPayload("ab".repeat(32), "0f".repeat(16), "Work & Läptop 100% +*", 47800, listOf("192.168.1.4", "10.0.0.2"))
        assertEquals(p, QrPayload.parse(p.toUri()))
        for (bad in listOf("", "https://x", p.toUri().replace("192.168.1.4", "evil.example"), p.toUri().replace("p=47800", "p=0")))
            assertFailsWith<LinkException>(bad) { QrPayload.parse(bad) }
    }

    @Test fun names() {
        for (bad in listOf("", "/etc/passwd", "../x", "a/../../x", "a//b", "./a", "a/\u0000", "...", "a/ ./b")) assertNull(Names.sanitize(bad), bad)
        assertEquals("Trip/día 1.jpg", Names.sanitize("Trip/día 1.jpg"))
        assertEquals("C_evil", Names.sanitize("C:evil"))
    }

    @Test fun onlyWebLinks() {
        for (ok in listOf("https://example.org", "http://a.b/c?d=e&f=%20#g", "HTTPS://Example.org/ü", "https://[::1]:80/")) assertTrue(Names.webLink(ok), ok)
        for (bad in listOf("", "https://", "https:///etc", "file:///etc/passwd", "javascript:alert(1)", "-x", "https://-x", "https://a b", "https://a\n", "https://a\"b", "intent://x"))
            assertFalse(Names.webLink(bad), bad)
        assertFalse(Names.webLink("https://a/" + "b".repeat(4096)))
    }

    @Test fun transportChoice() {
        fun c(t: Transport, bps: Double?, rtt: Double, drops: Int) = Selector.Candidate(t, bps, rtt, drops)
        val n = Transport.NETWORK; val u = Transport.USB
        assertNull(Selector.best(emptyList()))
        assertEquals(1, Selector.best(listOf(c(n, null, 5.0, 0), c(u, null, 5.0, 0))))
        assertEquals(0, Selector.best(listOf(c(n, 90e6, 5.0, 0), c(u, 35e6, 1.0, 0))))
        assertEquals(1, Selector.best(listOf(c(n, 50e6, 5.0, 3), c(u, 40e6, 1.0, 0))))
    }
}
