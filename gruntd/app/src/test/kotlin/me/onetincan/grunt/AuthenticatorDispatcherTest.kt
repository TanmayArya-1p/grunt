package me.onetincan.grunt

import org.junit.Test

/**
 * Tests for [AuthenticatorDispatcher].
 *
 * The dispatcher exists because grunt used to collapse CTAPHID CBOR (CTAP2) and
 * MSG (CTAP1/U2F) into one opaque blob. The two framings are not
 * interchangeable, so a U2F client had its APDU parsed as CBOR and got a
 * confusing error rather than an honest refusal. These pin the routing.
 */
class AuthenticatorDispatcherTest {

    /**
     * A stand-in for the CTAP2 core.
     *
     * `Ctap2Core` is final and needs an approval gate, keys and a store to
     * construct, none of which the dispatcher touches. A lambda is the honest
     * shape of the dependency.
     */
    private fun ctap2(): AuthenticatorDispatcher.Ctap2Handler =
        AuthenticatorDispatcher.Ctap2Handler { request ->
            if (request.isNotEmpty() && request[0] == 0x04.toByte()) {
                byteArrayOf(0x00, 0xA0.toByte())
            } else {
                byteArrayOf(0x01)
            }
        }

    private fun dispatcher() = AuthenticatorDispatcher(ctap2())

    // ------------------------------------------------------------- wire values

    @Test
    fun `wire values match the proto`() {
        // These must agree with the Protocol enum in proto/grunt.proto. A drift
        // would silently misroute every request.
        assertEquals(1, AuthenticatorDispatcher.Protocol.CTAP2.wire)
        assertEquals(2, AuthenticatorDispatcher.Protocol.CTAP1.wire)
        assertEquals(0, AuthenticatorDispatcher.Protocol.UNSPECIFIED.wire)
    }

    @Test
    fun `an unknown wire value decodes to unspecified rather than throwing`() {
        // A newer laptop talking to an older phone should get a refusal, not a
        // crash mid-transaction.
        assertEquals(
            AuthenticatorDispatcher.Protocol.UNSPECIFIED,
            AuthenticatorDispatcher.Protocol.fromWire(99),
        )
        assertEquals(
            AuthenticatorDispatcher.Protocol.UNSPECIFIED,
            AuthenticatorDispatcher.Protocol.fromWire(-1),
        )
    }

    @Test
    fun `every real protocol round trips through the wire value`() {
        for (p in AuthenticatorDispatcher.Protocol.entries) {
            assertEquals(p, AuthenticatorDispatcher.Protocol.fromWire(p.wire))
        }
    }

    // ---------------------------------------------------------------- routing

    @Test
    fun `ctap2 getInfo reaches the core`() {
        val response = dispatcher().dispatch(AuthenticatorDispatcher.Protocol.CTAP2, byteArrayOf(0x04))
        assertEquals(0x00, response[0].toInt() and 0xff, "CTAP2 status success")
    }

    @Test
    fun `ctap1 is refused with the U2F status word`() {
        // The point of the whole tag. A U2F client gets 0x6D00, which is what
        // U2F defines for an unsupported instruction, not two bytes of CTAP2
        // status that it would misread.
        val response = dispatcher().dispatch(
            AuthenticatorDispatcher.Protocol.CTAP1,
            // A plausible U2F authenticate APDU: CLA INS P1 P2 ...
            byteArrayOf(0x00, 0x02, 0x03, 0x00),
        )
        assertContentEquals(byteArrayOf(0x6d, 0x00), response)
    }

    @Test
    fun `ctap1 refusal is a response, not an exception`() {
        // U2F clients read a status word; an exception would surface as a
        // transport failure and look like a broken key.
        val response = dispatcher().dispatch(
            AuthenticatorDispatcher.Protocol.CTAP1,
            ByteArray(0),
        )
        assertEquals(2, response.size, "a U2F status word is two bytes")
    }

    @Test
    fun `an untagged request is refused rather than assumed to be ctap2`() {
        // Guessing the framing would mean parsing bytes whose protocol we do not
        // know. A protocol error is the honest answer.
        val response = dispatcher().dispatch(
            AuthenticatorDispatcher.Protocol.UNSPECIFIED,
            byteArrayOf(0x04),
        )
        assertEquals(0x02, response[0].toInt() and 0xff, "CTAP2 INVALID_CBOR")
    }

    @Test
    fun `ctap2 and ctap1 do not produce the same response`() {
        // Guards against the dispatcher being reduced to a passthrough, which is
        // what it was before this work.
        val d = dispatcher()
        val ctap2 = d.dispatch(AuthenticatorDispatcher.Protocol.CTAP2, byteArrayOf(0x04))
        val ctap1 = d.dispatch(AuthenticatorDispatcher.Protocol.CTAP1, byteArrayOf(0x04))
        assertTrue(!ctap2.contentEquals(ctap1), "the two protocols must route differently")
    }

    private fun assertEquals(expected: Any?, actual: Any?, message: String = "") {
        if (expected != actual) {
            throw AssertionError("$message expected <$expected> but was <$actual>")
        }
    }

    private fun assertTrue(value: Boolean, message: String = "expected true") {
        if (!value) throw AssertionError(message)
    }

    private fun assertContentEquals(expected: ByteArray, actual: ByteArray) {
        if (!expected.contentEquals(actual)) {
            throw AssertionError(
                "expected <${expected.joinToString("") { "%02x".format(it) }}> " +
                    "but was <${actual.joinToString("") { "%02x".format(it) }}>",
            )
        }
    }
}
