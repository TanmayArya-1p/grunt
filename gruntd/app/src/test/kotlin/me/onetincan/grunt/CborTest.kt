package me.onetincan.grunt

import org.junit.Test


/**
 * Tests for [Cbor].
 *
 * These are plain JVM tests: no Android, no instrumentation, no device. Run with
 * `./gradlew :app:testDebugUnitTest`. The canonical-ordering test is the
 * important one: it is the exact bug Chrome caught on the Rust side.
 */
class CborTest {

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ------------------------------------------------------------- encoding

    @Test
    fun `small integers use the single-byte form`() {
        assertEquals("00", hex(Cbor.encode(Cbor.UInt(0))))
        assertEquals("17", hex(Cbor.encode(Cbor.UInt(23))))
    }

    @Test
    fun `24 uses the one-byte-argument form`() {
        // 24 no longer fits in the initial byte, so it becomes 0x18 0x18.
        assertEquals("1818", hex(Cbor.encode(Cbor.UInt(24))))
        assertEquals("18ff", hex(Cbor.encode(Cbor.UInt(255))))
    }

    @Test
    fun `boundary lengths pick the shortest form`() {
        assertEquals("190100", hex(Cbor.encode(Cbor.UInt(256))))
        assertEquals("19ffff", hex(Cbor.encode(Cbor.UInt(0xffff))))
        assertEquals("1a00010000", hex(Cbor.encode(Cbor.UInt(0x10000L))))
        assertEquals("1b0000000100000000", hex(Cbor.encode(Cbor.UInt(0x1_0000_0000L))))
    }

    @Test
    fun `negative integers use major type 1`() {
        // -1 encodes as 0x20, -24 as 0x37, -25 as 0x3818.
        assertEquals("20", hex(Cbor.encode(Cbor.NInt(-1))))
        assertEquals("37", hex(Cbor.encode(Cbor.NInt(-24))))
        assertEquals("3818", hex(Cbor.encode(Cbor.NInt(-25))))
        // COSE alg ES256 is -7.
        assertEquals("26", hex(Cbor.encode(Cbor.NInt(-7))))
    }

    @Test
    fun `the most negative long encodes as the largest one-argument form`() {
        // Long.MIN_VALUE = -2^63, so the CBOR argument is -1 - (-2^63) = 2^63-1.
        // A Long cannot reach the 2^64-1 argument, so this is the widest NInt.
        assertEquals("3b7fffffffffffffff", hex(Cbor.encode(Cbor.NInt(Long.MIN_VALUE))))
    }

    @Test
    fun `byte and text strings encode their length then content`() {
        assertEquals("4401020304", hex(Cbor.encode(Cbor.Bytes(byteArrayOf(1, 2, 3, 4)))))
        // "IDO" is three bytes, so the initial byte is 0x63 not 0x64.
        assertEquals("6349444f", hex(Cbor.encode(Cbor.Text("IDO"))))
    }

    @Test
    fun `empty containers encode as one byte`() {
        assertEquals("80", hex(Cbor.encode(Cbor.Arr(emptyList()))))
        assertEquals("a0", hex(Cbor.encode(Cbor.Map(emptyList()))))
        assertEquals("40", hex(Cbor.encode(Cbor.Bytes(ByteArray(0)))))
    }

    // --------------------------------------------------- canonical ordering

    @Test
    fun `map keys are sorted by encoded length then lexically`() {
        // The exact getInfo shape Chrome rejected when it was mis-ordered.
        // aaguid(6) < options(7) < versions(8).
        val m = Cbor.Map(
            Cbor.Text("versions") to Cbor.Arr(listOf(Cbor.Text("FIDO_2_0"))),
            Cbor.Text("aaguid") to Cbor.Bytes(ByteArray(16)),
            Cbor.Text("options") to Cbor.Map(emptyList()),
        )
        val encoded = hex(Cbor.encode(m))
        val aaguidAt = encoded.indexOf("616167756964")
        val optionsAt = encoded.indexOf("6f7074696f6e73")
        val versionsAt = encoded.indexOf("76657273696f6e73")

        assertTrue(aaguidAt in 1 until optionsAt, "aaguid must precede options")
        assertTrue(optionsAt < versionsAt, "options must precede versions")
    }

    @Test
    fun `insertion order does not affect the encoding`() {
        val forward = Cbor.Map(
            Cbor.Text("aaguid") to Cbor.Bytes(ByteArray(16)),
            Cbor.Text("options") to Cbor.Map(emptyList()),
            Cbor.Text("versions") to Cbor.Arr(listOf(Cbor.Text("FIDO_2_0"))),
        )
        val backward = Cbor.Map(
            Cbor.Text("versions") to Cbor.Arr(listOf(Cbor.Text("FIDO_2_0"))),
            Cbor.Text("options") to Cbor.Map(emptyList()),
            Cbor.Text("aaguid") to Cbor.Bytes(ByteArray(16)),
        )
        assertContentEquals(Cbor.encode(forward), Cbor.encode(backward))
    }

    @Test
    fun `shorter keys sort before longer ones even when lexically later`() {
        // "z" (1 byte) must precede "aa" (2 bytes), though "aa" < "z" lexically.
        val m = Cbor.Map(
            Cbor.Text("aa") to Cbor.UInt(1),
            Cbor.Text("z") to Cbor.UInt(2),
        )
        assertTrue(hex(Cbor.encode(m)).endsWith("617a0262616101"))
    }

    // -------------------------------------------------------------- decoding

    @Test
    fun `round trips every supported type`() {
        val values = listOf(
            Cbor.UInt(0), Cbor.UInt(23), Cbor.UInt(24), Cbor.UInt(0xffff),
            Cbor.UInt(0x1_0000_0000L),
            Cbor.NInt(-1), Cbor.NInt(-7), Cbor.NInt(-0x1_0000_0000L),
            Cbor.Bytes(byteArrayOf(0, 1, 2)),
            Cbor.Bytes(ByteArray(300) { (it % 256).toByte() }),
            Cbor.Text(""),
            Cbor.Text("hello"),
            Cbor.Text("üñïçödé 🔑"),
            Cbor.Arr(listOf(Cbor.UInt(1), Cbor.Text("two"))),
            Cbor.Map(Cbor.Text("k") to Cbor.UInt(9)),
        )
        for (v in values) {
            assertEquals(v, Cbor.decode(Cbor.encode(v)), "round trip failed for $v")
        }
    }

    @Test
    fun `rejects trailing bytes`() {
        assertFailsWith<Cbor.DecodeException> {
            Cbor.decode(unhex("0000"))
        }
    }

    @Test
    fun `rejects empty input`() {
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(ByteArray(0)) }
    }

    @Test
    fun `rejects indefinite-length items`() {
        // 0x5f is an indefinite-length byte string: legal CBOR, not legal CTAP2.
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(unhex("5f41004101ff")) }
    }

    @Test
    fun `rejects non-canonical integer encodings`() {
        // 5 encoded as 0x1805; canonical is 0x05. Rejecting keeps a map key
        // from having two byte representations.
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(unhex("1805")) }
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(unhex("1900ff")) }
    }

    @Test
    fun `rejects a length that runs past the end`() {
        // Claims a 4-byte string but supplies one byte.
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(unhex("4401")) }
    }

    @Test
    fun `rejects truncated argument bytes`() {
        assertFailsWith<Cbor.DecodeException> { Cbor.decode(unhex("1a0102")) }
    }

    @Test
    fun `decodes the canonical getInfo response we emit`() {
        // Exactly the bytes the Rust side produces and Chrome accepts.
        val raw = unhex(
            "00" +
                "a3" +
                "66616167756964" + "50" + "00".repeat(16) +
                "676f7074696f6e73" + "a0" +
                "6876657273696f6e73" + "81" + "68" + "4649444f5f325f30"
        )
        val reader = Cbor.Reader(raw)
        assertEquals(Cbor.UInt(0), reader.read(), "CTAP2 status")
        val map = reader.read() as Cbor.Map
        assertEquals(3, map.entries.size)
        assertTrue(reader.atEnd())
    }
}
