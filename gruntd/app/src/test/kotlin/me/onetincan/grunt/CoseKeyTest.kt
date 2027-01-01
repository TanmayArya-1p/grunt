package me.onetincan.grunt

import java.security.KeyStore
import org.junit.Test

/**
 * Tests for [CoseKey], the ES256 public key that goes into attested credential
 * data.
 *
 * The canonical-ordering test is the one that matters most. A COSE map that is
 * structurally valid but not canonically ordered is accepted by a lenient
 * parser and rejected by a strict one, which is the exact failure that cost
 * real time on the Rust side. Everything else here guards the field numbers and
 * the coordinate width, both of which are interfaces to the relying party
 * rather than local choices.
 *
 * Plain JVM: no Android, no Keystore. The Keystore-backed reader
 * (`StrongBoxKeys.publicKey`) is exercised reflectively so this file compiles
 * under the bare `verify-kotlin.sh` runner too; see that test's comment for
 * what it does and does not prove.
 */
class CoseKeyTest {

    private fun key(x: ByteArray = ByteArray(32) { 0x11 }, y: ByteArray = ByteArray(32) { 0x22 }) =
        CoseKey(x, y)

    /** The decoded map, for assertions that read better on structure than bytes. */
    private fun decode(key: CoseKey): Cbor.Map = Cbor.decode(key.encode()) as Cbor.Map

    private fun Cbor.Map.value(label: Int): Cbor.Value? =
        entries.firstOrNull { (k, _) -> k == labelValue(label) }?.second

    private fun labelValue(label: Int): Cbor.Value =
        if (label >= 0) Cbor.UInt(label.toLong()) else Cbor.NInt(label.toLong())

    // -------------------------------------------------------------- structure

    @Test
    fun `the COSE map has exactly the five ES256 entries`() {
        val map = decode(key())
        assertEquals(5, map.entries.size, "an ES256 COSE_Key has 5 fields")
    }

    @Test
    fun `the COSE map uses labels 1 3 -1 -2 -3 and nothing else`() {
        val labels = decode(key()).entries.map { (k, _) -> k }
        assertEquals(
            listOf(
                labelValue(CoseKey.KTY),
                labelValue(CoseKey.ALG),
                labelValue(CoseKey.CRV),
                labelValue(CoseKey.X),
                labelValue(CoseKey.Y),
            ),
            labels,
        )
    }

    @Test
    fun `kty alg and crv carry the ES256 values`() {
        val map = decode(key())
        assertEquals(2L, (map.value(1) as Cbor.UInt).value, "kty must be 2 (EC2)")
        assertEquals(-7L, (map.value(3) as Cbor.NInt).value, "alg must be -7 (ES256)")
        assertEquals(1L, (map.value(-1) as Cbor.UInt).value, "crv must be 1 (P-256)")
    }

    @Test
    fun `x and y are carried as byte strings of exactly 32 bytes`() {
        val encoded = key(x = ByteArray(32) { 0x11 }, y = ByteArray(32) { 0x22 })
        val map = decode(encoded)

        val x = map.value(-2) as Cbor.Bytes
        val y = map.value(-3) as Cbor.Bytes
        assertEquals(32, x.value.size)
        assertEquals(32, y.value.size)
        assertContentEquals(ByteArray(32) { 0x11 }, x.value, "x must be preserved verbatim")
        assertContentEquals(ByteArray(32) { 0x22 }, y.value, "y must be preserved verbatim")
    }

    // -------------------------------------------------------------- canonical

    @Test
    fun `the encoding is canonical - re-encoding the sorted map is byte-identical`() {
        val encoded = key().encode()

        // The same parse-and-resort round trip that caught the Rust bug: if the
        // encoder emitted any other order, sorting the decoded entries would
        // produce different bytes.
        val map = Cbor.decode(encoded) as Cbor.Map
        val resorted = Cbor.encode(Cbor.Map(map.sortedEntries()))

        assertContentEquals(resorted, encoded, "COSE_Key map is not canonically ordered")
    }

    @Test
    fun `the canonical order is 1 and 3 before -1 -2 and -3`() {
        // The 1-byte labels sort before the 2-byte ones. Pinned literally
        // because this is the order an RP's strict parser expects.
        val order = decode(key()).sortedEntries().map { (k, _) -> k }
        assertEquals(
            listOf(
                labelValue(1),
                labelValue(3),
                labelValue(-1),
                labelValue(-2),
                labelValue(-3),
            ),
            order,
        )
    }

    @Test
    fun `the map header is a definite-length 5-entry map`() {
        // 0xa5 = major type 5 (map), 5 entries. Indefinite length (0xbf) would
        // be rejected outright by CTAP2.
        assertEquals(0xa5, key().encode()[0].toInt() and 0xff)
    }

    // ------------------------------------------------------------ coordinates

    @Test
    fun `a short coordinate is left-padded to 32 bytes`() {
        // Two bytes of value; the platform can return these for a coordinate
        // whose leading bytes are zero.
        val short = byteArrayOf(0x01, 0x02)
        val map = decode(key(x = short, y = short))

        val x = (map.value(-2) as Cbor.Bytes).value
        assertEquals(32, x.size, "a short coordinate must be padded to 32 bytes")
        assertContentEquals(ByteArray(30) + short, x, "padding must be on the left")
        assertContentEquals(byteArrayOf(0x01, 0x02), x.copyOfRange(30, 32), "value must be preserved")
    }

    @Test
    fun `a 32-byte coordinate is unchanged`() {
        val full = ByteArray(32) { (it + 1).toByte() }
        val map = decode(key(x = full, y = full))
        assertContentEquals(full, (map.value(-2) as Cbor.Bytes).value)
        assertContentEquals(full, (map.value(-3) as Cbor.Bytes).value)
    }

    @Test
    fun `an empty coordinate pads to 32 zero bytes rather than being rejected`() {
        // Zero is a mathematically valid field element; CoseKey is not the
        // place to enforce that a key is on the curve. What matters is width.
        val map = decode(key(x = ByteArray(0), y = ByteArray(0)))
        assertContentEquals(ByteArray(32), (map.value(-2) as Cbor.Bytes).value)
    }

    @Test
    fun `an over-long coordinate is rejected with a message naming the field`() {
        val tooLong = ByteArray(33)
        val e = assertFailsWith<IllegalArgumentException>("x must be rejected") {
            CoseKey(x = tooLong, y = ByteArray(32))
        }
        assertTrue(e.message!!.contains("x"), "the message must name the offending coordinate: ${e.message}")

        assertFailsWith<IllegalArgumentException>("y must be rejected") {
            CoseKey(x = ByteArray(32), y = tooLong)
        }
    }

    @Test
    fun `the padded coordinate is exposed as exactly 32 bytes on the value`() {
        val k = key(x = byteArrayOf(0x7f), y = byteArrayOf(0x01, 0x02, 0x03))
        assertEquals(32, k.paddedX.size)
        assertEquals(32, k.paddedY.size)
    }

    // ------------------------------------------------------- variable length

    @Test
    fun `coordinates of different lengths encode independently`() {
        val map = decode(key(x = byteArrayOf(0x0a), y = ByteArray(32) { 0xff.toByte() }))
        val x = (map.value(-2) as Cbor.Bytes).value
        val y = (map.value(-3) as Cbor.Bytes).value
        assertContentEquals(ByteArray(31) + byteArrayOf(0x0a), x)
        assertContentEquals(ByteArray(32) { 0xff.toByte() }, y)
    }

    // --------------------------------------------------------------- equality

    @Test
    fun `equality compares coordinate content, not array identity`() {
        val a = key()
        val b = key()
        assertEquals(a, b, "two keys with equal coordinates are equal")
        assertEquals(a.hashCode(), b.hashCode())
        assertTrue(a != key(y = ByteArray(32) { 0x23 }), "different y means a different key")
    }

    // ------------------------------------------------------------- keystore

    @Test
    fun `StrongBoxKeys publicKey on a missing alias throws rather than returning zeros`() {
        // WHY REFLECTION: `StrongBoxKeys` imports `android.security.keystore.*`,
        // so the standalone runner (verify-kotlin.sh) deliberately excludes it
        // from the Android-free compile. Reaching it reflectively keeps this
        // test compiling under both Gradle and the bare runner, while still
        // asserting the real class when it is present.
        //
        // The constructor is called with a plain in-memory `KeyStore`, which is
        // the injected dependency the class already takes. That avoids touching
        // the "AndroidKeyStore" provider, which does not exist off device, and
        // reaches the alias check directly.
        //
        // What this does NOT prove: that a real device's Keystore returns an
        // `ECPublicKey` whose affine coordinates are the generated ones. That
        // needs hardware; see the note in the summary.
        val clazz = try {
            Class.forName("me.onetincan.grunt.StrongBoxKeys")
        } catch (e: ClassNotFoundException) {
            return // not on this classpath (standalone runner); nothing to test
        }

        val keystore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        // Two-argument constructor: the Keystore, then whether keys demand
        // biometric auth. Kotlin's default-value overloads are synthetic and not
        // visible to reflection, so both are passed explicitly.
        val instance = clazz
            .getConstructor(KeyStore::class.java, Boolean::class.javaPrimitiveType)
            .newInstance(keystore, true)
        val publicKey = clazz.getMethod("publicKey", String::class.java)

        val e = assertFailsWith<NoSecureHardwareException>("a missing alias must throw") {
            try {
                publicKey.invoke(instance, "grunt.cred.does.not.exist")
            } catch (wrapped: java.lang.reflect.InvocationTargetException) {
                throw wrapped.targetException
            }
        }
        assertTrue(e.message!!.contains("does.not.exist"), "the message must name the alias: ${e.message}")
    }
}
