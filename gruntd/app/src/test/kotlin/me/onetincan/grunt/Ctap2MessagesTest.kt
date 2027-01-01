package me.onetincan.grunt

import org.junit.Test

/**
 * Tests for [Ctap2Messages] parsing and [AuthenticatorData].
 *
 * These are the pieces that turn a client's bytes into a signature. A parsing
 * bug here either rejects valid requests or, worse, signs something the user
 * did not see, so the malformed cases matter as much as the happy path.
 */
class Ctap2MessagesTest {

    // --------------------------------------------------------------- helpers

    private fun mcRequest(
        clientDataHash: ByteArray = ByteArray(32) { 0x11 },
        rpId: String = "example.com",
        userId: ByteArray = byteArrayOf(1, 2, 3),
        algs: List<Int> = listOf(-7),
        exclude: List<ByteArray> = emptyList(),
        options: Cbor.Map? = null,
    ): ByteArray {
        val entries = mutableListOf<Pair<Cbor.Value, Cbor.Value>>(
            Cbor.UInt(1) to Cbor.Bytes(clientDataHash),
            Cbor.UInt(2) to Cbor.Map(
                Cbor.Text("id") to Cbor.Text(rpId),
                Cbor.Text("name") to Cbor.Text("Example"),
            ),
            Cbor.UInt(3) to Cbor.Map(
                Cbor.Text("id") to Cbor.Bytes(userId),
                Cbor.Text("name") to Cbor.Text("alice"),
                Cbor.Text("displayName") to Cbor.Text("Alice"),
            ),
            Cbor.UInt(4) to Cbor.Arr(
                algs.map { Cbor.Map(Cbor.Text("alg") to Cbor.NInt(it.toLong()), Cbor.Text("type") to Cbor.Text("public-key")) },
            ),
        )
        if (exclude.isNotEmpty()) {
            entries += Cbor.UInt(5) to Cbor.Arr(exclude.map { Cbor.Map(Cbor.Text("id") to Cbor.Bytes(it)) })
        }
        if (options != null) entries += Cbor.UInt(7) to options
        return Cbor.encode(Cbor.Map(entries))
    }

    private fun gaRequest(
        rpId: String = "example.com",
        clientDataHash: ByteArray = ByteArray(32) { 0x22 },
        allow: List<ByteArray> = emptyList(),
        options: Cbor.Map? = null,
    ): ByteArray {
        val entries = mutableListOf<Pair<Cbor.Value, Cbor.Value>>(
            Cbor.UInt(1) to Cbor.Text(rpId),
            Cbor.UInt(2) to Cbor.Bytes(clientDataHash),
        )
        if (allow.isNotEmpty()) {
            entries += Cbor.UInt(3) to Cbor.Arr(allow.map { Cbor.Map(Cbor.Text("id") to Cbor.Bytes(it)) })
        }
        if (options != null) entries += Cbor.UInt(6) to options
        return Cbor.encode(Cbor.Map(entries))
    }

    // -------------------------------------------------------- makeCredential

    @Test
    fun `parses a well-formed makeCredential request`() {
        val r = Ctap2Messages.parseMakeCredential(mcRequest())
        assertEquals("example.com", r.rpId)
        assertEquals("Example", r.rpName)
        assertEquals("alice", r.userName)
        assertEquals("Alice", r.userDisplayName)
        assertEquals(listOf(-7), r.algorithms)
        assertTrue(r.userId.contentEquals(byteArrayOf(1, 2, 3)))
        assertEquals(32, r.clientDataHash.size)
    }

    @Test
    fun `reads the rk and uv options`() {
        val opts = Cbor.Map(
            Cbor.Text("rk") to Cbor.Simple(true),
            Cbor.Text("uv") to Cbor.Simple(true),
        )
        val r = Ctap2Messages.parseMakeCredential(mcRequest(options = opts))
        assertTrue(r.residentKey)
        assertTrue(r.userVerification)
    }

    @Test
    fun `absent options default to false, not to a guess`() {
        val r = Ctap2Messages.parseMakeCredential(mcRequest())
        assertTrue(!r.residentKey)
        assertTrue(!r.userVerification)
    }

    @Test
    fun `integers are accepted where booleans are expected`() {
        // Some clients send 1/0 rather than true/false.
        val opts = Cbor.Map(Cbor.Text("rk") to Cbor.UInt(1), Cbor.Text("uv") to Cbor.UInt(0))
        val r = Ctap2Messages.parseMakeCredential(mcRequest(options = opts))
        assertTrue(r.residentKey)
        assertTrue(!r.userVerification)
    }

    @Test
    fun `parses the excludeList`() {
        val r = Ctap2Messages.parseMakeCredential(
            mcRequest(exclude = listOf(byteArrayOf(9, 9), byteArrayOf(8))),
        )
        assertEquals(2, r.excludeCredentials.size)
        assertTrue(r.excludeCredentials[0].contentEquals(byteArrayOf(9, 9)))
    }

    @Test
    fun `rejects a non-32-byte clientDataHash`() {
        val e = assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(mcRequest(clientDataHash = ByteArray(31)))
        }
        assertEquals(Ctap2Core.CtapStatus.INVALID_LENGTH, e.status)
    }

    @Test
    fun `rejects an empty rp id`() {
        val e = assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(mcRequest(rpId = ""))
        }
        assertEquals(Ctap2Core.CtapStatus.INVALID_CBOR, e.status)
    }

    @Test
    fun `rejects a malformed body`() {
        val e = assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(byteArrayOf(0xff.toByte(), 0x00))
        }
        assertEquals(Ctap2Core.CtapStatus.INVALID_CBOR, e.status)
    }

    @Test
    fun `rejects an empty body`() {
        assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(ByteArray(0))
        }
    }

    @Test
    fun `rejects a body that is not a map`() {
        assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(Cbor.encode(Cbor.Arr(emptyList())))
        }
    }

    @Test
    fun `rejects a request with no algorithm list`() {
        // Empty pubKeyCredParams.
        val bad = Cbor.encode(Cbor.Map(
            Cbor.UInt(1) to Cbor.Bytes(ByteArray(32)),
            Cbor.UInt(2) to Cbor.Map(Cbor.Text("id") to Cbor.Text("x.com")),
            Cbor.UInt(3) to Cbor.Map(Cbor.Text("id") to Cbor.Bytes(byteArrayOf(1))),
            Cbor.UInt(4) to Cbor.Arr(emptyList()),
        ))
        val e = assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseMakeCredential(bad)
        }
        assertEquals(Ctap2Core.CtapStatus.INVALID_CBOR, e.status)
    }

    // --------------------------------------------------------- getAssertion

    @Test
    fun `parses a well-formed getAssertion request`() {
        val r = Ctap2Messages.parseGetAssertion(gaRequest())
        assertEquals("example.com", r.rpId)
        assertEquals(32, r.clientDataHash.size)
        assertEquals(0, r.allowCredentials.size)
    }

    @Test
    fun `parses the allowList`() {
        val r = Ctap2Messages.parseGetAssertion(gaRequest(allow = listOf(byteArrayOf(1, 2))))
        assertEquals(1, r.allowCredentials.size)
        assertTrue(r.allowCredentials[0].contentEquals(byteArrayOf(1, 2)))
    }

    @Test
    fun `absent uv and up default to true per the spec`() {
        val r = Ctap2Messages.parseGetAssertion(gaRequest())
        assertTrue(r.userVerification, "uv must default to true")
        assertTrue(r.userPresence, "up must default to true")
    }

    @Test
    fun `explicit uv false is honoured`() {
        val r = Ctap2Messages.parseGetAssertion(
            gaRequest(options = Cbor.Map(Cbor.Text("uv") to Cbor.Simple(false))),
        )
        assertTrue(!r.userVerification)
    }

    @Test
    fun `rejects a getAssertion with no rpId`() {
        val bad = Cbor.encode(Cbor.Map(Cbor.UInt(2) to Cbor.Bytes(ByteArray(32))))
        assertFailsWith<Ctap2Messages.ParseException> { Ctap2Messages.parseGetAssertion(bad) }
    }

    @Test
    fun `rejects a getAssertion with a short clientDataHash`() {
        val e = assertFailsWith<Ctap2Messages.ParseException> {
            Ctap2Messages.parseGetAssertion(gaRequest(clientDataHash = ByteArray(16)))
        }
        assertEquals(Ctap2Core.CtapStatus.INVALID_LENGTH, e.status)
    }

    // -------------------------------------------------------- authenticator data

    @Test
    fun `authenticator data has the documented header layout`() {
        val authData = AuthenticatorData.build(
            rpId = "example.com",
            flags = Ctap2Core.FLAG_UP,
            signCount = 5,
            aaguid = null,
            credentialId = null,
            cosePublicKey = null,
        )
        assertEquals(37, authData.size)
        // rpIdHash is SHA-256(rpId).
        assertTrue(
            authData.copyOfRange(0, 32)
                .contentEquals(AuthenticatorData.sha256("example.com".toByteArray())),
        )
        assertEquals(Ctap2Core.FLAG_UP, authData[32].toInt() and 0xff)
        // signCount is big-endian at offset 33.
        assertEquals(5, authData[36].toInt())
    }

    @Test
    fun `signCount is big-endian and 32-bit`() {
        val authData = AuthenticatorData.build(
            rpId = "x",
            flags = 0,
            signCount = 0x01020304,
            aaguid = null,
            credentialId = null,
            cosePublicKey = null,
        )
        assertEquals(0x01, authData[33].toInt() and 0xff)
        assertEquals(0x02, authData[34].toInt() and 0xff)
        assertEquals(0x03, authData[35].toInt() and 0xff)
        assertEquals(0x04, authData[36].toInt() and 0xff)
    }

    @Test
    fun `attested credential data is appended when AT is set`() {
        val aaguid = ByteArray(16) { it.toByte() }
        val id = byteArrayOf(7, 7, 7)
        val key = byteArrayOf(1, 2, 3, 4)
        val authData = AuthenticatorData.build(
            rpId = "example.com",
            flags = Ctap2Core.FLAG_UP or Ctap2Core.FLAG_AT,
            signCount = 0,
            aaguid = aaguid,
            credentialId = id,
            cosePublicKey = key,
        )
        // 37 header + 16 aaguid + 2 length + 3 id + 4 key
        assertEquals(37 + 16 + 2 + 3 + 4, authData.size)
        assertTrue(authData.copyOfRange(37, 53).contentEquals(aaguid))
        assertEquals(0, authData[53].toInt())
        assertEquals(3, authData[54].toInt(), "credential id length is big-endian")
        assertTrue(authData.copyOfRange(55, 58).contentEquals(id))
        assertTrue(authData.copyOfRange(58, 62).contentEquals(key))
    }

    @Test
    fun `supplying attested data without the AT flag is a programming error`() {
        assertFailsWith<IllegalArgumentException> {
            AuthenticatorData.build(
                rpId = "x",
                flags = Ctap2Core.FLAG_UP,
                signCount = 0,
                aaguid = ByteArray(16),
                credentialId = byteArrayOf(1),
                cosePublicKey = byteArrayOf(2),
            )
        }
    }

    @Test
    fun `a wrong-size aaguid is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            AuthenticatorData.build(
                rpId = "x",
                flags = Ctap2Core.FLAG_AT,
                signCount = 0,
                aaguid = ByteArray(8),
                credentialId = byteArrayOf(1),
                cosePublicKey = byteArrayOf(2),
            )
        }
    }

    // ------------------------------------------------------------- responses

    @Test
    fun `the assertion response has the documented shape`() {
        val encoded = Ctap2Messages.encodeGetAssertionResponse(
            credentialId = byteArrayOf(1, 2),
            authData = ByteArray(37),
            signature = byteArrayOf(3, 4, 5),
            userId = byteArrayOf(9),
            userName = "alice",
            userDisplayName = "Alice",
        )
        val map = Cbor.decode(encoded) as Cbor.Map
        // Keys 1 credential, 2 authData, 3 signature, 4 user.
        assertEquals(4, map.entries.size)
        assertTrue(map.entries.any { (k, _) -> (k as? Cbor.UInt)?.value == 1L })
        assertTrue(map.entries.any { (k, _) -> (k as? Cbor.UInt)?.value == 4L })
    }

    @Test
    fun `the makeCredential response declares packed self-attestation`() {
        val encoded = Ctap2Messages.encodeMakeCredentialResponse(ByteArray(37))
        val map = Cbor.decode(encoded) as Cbor.Map
        val fmt = map.entries.first { (k, _) -> (k as? Cbor.UInt)?.value == 1L }.second as Cbor.Text
        assertEquals("packed", fmt.value)
        val stmt = map.entries.first { (k, _) -> (k as? Cbor.UInt)?.value == 3L }.second as Cbor.Map
        assertEquals(0, stmt.entries.size, "self-attestation carries an empty attStmt")
    }

    @Test
    fun `responses are canonical CBOR`() {
        val encoded = Ctap2Messages.encodeGetAssertionResponse(
            byteArrayOf(1), ByteArray(37), byteArrayOf(2), byteArrayOf(3), "a", "A",
        )
        val map = Cbor.decode(encoded) as Cbor.Map
        assertTrue(
            Cbor.encode(Cbor.Map(map.sortedEntries())).contentEquals(encoded),
            "response encoding is not canonical",
        )
    }
}
