package me.onetincan.grunt

import org.junit.Test


/**
 * Tests for [Ctap2Core].
 *
 * Plain-JVM: no Android, no device. `StrongBoxKeys` is Android-only, so these
 * tests exercise the paths that do not need it, dispatch, error handling and
 * the `getInfo` encoding, which is the one response a browser will parse.
 *
 * The canonical-ordering assertion is the important one: it is the exact bug
 * Chrome caught on the Rust side, and it must not reappear here.
 */
class Ctap2CoreTest {

    /** An approval gate that records whether it was consulted. */
    private class RecordingGate(private val verdict: Boolean) : ApprovalGate {
        var calls = 0
        var lastRpId: String? = null
        var lastOrigin: String? = null
        override fun approve(rpId: String, origin: String): Boolean {
            calls++
            lastRpId = rpId
            lastOrigin = origin
            return verdict
        }
    }

    /** An approval gate that throws, to prove a failure is never consent. */
    private class ThrowingGate : ApprovalGate {
        override fun approve(rpId: String, origin: String): Boolean =
            throw IllegalStateException("the prompt could not be shown")
    }

    private fun core(gate: ApprovalGate = DenyAllApprovalGate()) =
        Ctap2Core(gate, keys = FakeKeys(), credentials = InMemoryCredentialStore())

    /** A minimal valid makeCredential body, command byte included. */
    private fun makeCredentialBody(
        alg: Int = -7,
        exclude: ByteArray? = null,
    ): ByteArray {
        val entries = mutableListOf<Pair<Cbor.Value, Cbor.Value>>(
            Cbor.UInt(1) to Cbor.Bytes(ByteArray(32)),
            Cbor.UInt(2) to Cbor.Map(Cbor.Text("id") to Cbor.Text("example.com")),
            Cbor.UInt(3) to Cbor.Map(
                Cbor.Text("id") to Cbor.Bytes(byteArrayOf(1)),
                Cbor.Text("name") to Cbor.Text("alice"),
            ),
            Cbor.UInt(4) to Cbor.Arr(
                listOf(Cbor.Map(Cbor.Text("alg") to Cbor.NInt(alg.toLong()))),
            ),
        )
        if (exclude != null) {
            entries += Cbor.UInt(5) to Cbor.Arr(
                listOf(Cbor.Map(Cbor.Text("id") to Cbor.Bytes(exclude))),
            )
        }
        return byteArrayOf(0x01) + Cbor.encode(Cbor.Map(entries))
    }

    /** A minimal valid getAssertion body, command byte included. */
    private fun getAssertionBody(): ByteArray {
        val map = Cbor.Map(
            Cbor.UInt(1) to Cbor.Text("example.com"),
            Cbor.UInt(2) to Cbor.Bytes(ByteArray(32)),
        )
        return byteArrayOf(0x02) + Cbor.encode(map)
    }

    // ------------------------------------------------------------- dispatch

    @Test
    fun `an empty request is an invalid-length error, not a crash`() {
        assertContentEquals(Cbor.status(0x03), core().handle(ByteArray(0)))
    }

    @Test
    fun `an unknown command fails closed with invalid-command`() {
        assertContentEquals(Cbor.status(0x01), core().handle(byteArrayOf(0x7f)))
    }

    @Test
    fun `makeCredential with a malformed body is an invalid-CBOR error, not a crash`() {
        // The command is now implemented, so a bad body is a parse failure.
        // The point of this test is that it fails closed rather than throwing.
        val resp = core().handle(byteArrayOf(0x01, 0xa0.toByte()))
        assertContentEquals(Cbor.status(0x02), resp, "expected INVALID_CBOR")
    }

    @Test
    fun `getAssertion with a malformed body is an invalid-CBOR error, not a crash`() {
        val resp = core().handle(byteArrayOf(0x02, 0xa0.toByte()))
        assertContentEquals(Cbor.status(0x02), resp, "expected INVALID_CBOR")
    }

    @Test
    fun `clientPIN is refused because there is no PIN implementation`() {
        // Advertising clientPin without implementing it makes browsers try to
        // set a PIN and then fail confusingly.
        assertContentEquals(Cbor.status(0x2B), core().handle(byteArrayOf(0x06, 0xa0.toByte())))
    }

    @Test
    fun `a denied approval blocks makeCredential`() {
        // The deny-all gate must stop credential creation outright.
        val keys = FakeKeys()
        val c = Ctap2Core(DenyAllApprovalGate(), keys, InMemoryCredentialStore())
        val resp = c.handle(makeCredentialBody())
        assertContentEquals(Cbor.status(0x27), resp, "expected OPERATION_DENIED")
        assertTrue(!keys.generated, "no key may be generated when approval is denied")
    }

    @Test
    fun `a throwing approval gate is treated as denial, never as consent`() {
        val keys = FakeKeys()
        val c = Ctap2Core(ThrowingGate(), keys, InMemoryCredentialStore())
        val resp = c.handle(makeCredentialBody())
        assertContentEquals(Cbor.status(0x27), resp, "a broken gate must deny")
        assertTrue(!keys.generated, "no key may be generated when the gate throws")
    }

    @Test
    fun `an approved makeCredential stores a credential and returns an attestation`() {
        val store = InMemoryCredentialStore()
        val keys = FakeKeys()
        val c = Ctap2Core(RecordingGate(true), keys, store)

        val resp = c.handle(makeCredentialBody())
        assertEquals(0x00, resp[0].toInt() and 0xff, "makeCredential must succeed")
        assertTrue(keys.generated, "the key must be generated on approval")
        assertEquals(1, store.all().size)
        assertEquals("example.com", store.all()[0].rpId)
    }

    @Test
    fun `makeCredential refuses when the RP does not accept ES256`() {
        // RS256 only; this authenticator cannot produce it.
        val c = Ctap2Core(RecordingGate(true), FakeKeys(), InMemoryCredentialStore())
        val resp = c.handle(makeCredentialBody(alg = -257))
        assertContentEquals(Cbor.status(0x26), resp, "expected UNSUPPORTED_ALGORITHM")
    }

    @Test
    fun `makeCredential refuses a duplicate listed in excludeCredentials`() {
        val store = InMemoryCredentialStore()
        store.put(
            StoredCredential(
                credentialId = byteArrayOf(5, 5, 5, 5),
                rpId = "example.com",
                userHandle = byteArrayOf(1),
                keyAlias = "grunt.cred.x",
            ),
        )
        val c = Ctap2Core(RecordingGate(true), FakeKeys(), store)
        val resp = c.handle(makeCredentialBody(exclude = byteArrayOf(5, 5, 5, 5)))
        assertContentEquals(Cbor.status(0x12), resp, "expected INVALID_CREDENTIAL")
    }

    @Test
    fun `getAssertion with no matching credential is NO_CREDENTIALS`() {
        val c = Ctap2Core(RecordingGate(true), FakeKeys(), InMemoryCredentialStore())
        val resp = c.handle(getAssertionBody())
        assertContentEquals(Cbor.status(0x2E), resp, "expected NO_CREDENTIALS")
    }

    @Test
    fun `a denied approval blocks getAssertion`() {
        val store = InMemoryCredentialStore()
        store.put(
            StoredCredential(
                credentialId = byteArrayOf(1, 2, 3, 4),
                rpId = "example.com",
                userHandle = byteArrayOf(1),
                keyAlias = "grunt.cred.x",
            ),
        )
        val c = Ctap2Core(DenyAllApprovalGate(), FakeKeys(), store)
        val resp = c.handle(getAssertionBody())
        assertContentEquals(Cbor.status(0x27), resp, "expected OPERATION_DENIED")
    }

    @Test
    fun `an approved getAssertion bumps and persists the signature counter`() {
        val store = InMemoryCredentialStore()
        store.put(
            StoredCredential(
                credentialId = byteArrayOf(1, 2, 3, 4),
                rpId = "example.com",
                userHandle = byteArrayOf(1),
                keyAlias = "grunt.cred.x",
                signCount = 7,
            ),
        )
        val c = Ctap2Core(RecordingGate(true), FakeKeys(), store)
        val resp = c.handle(getAssertionBody())
        assertEquals(0x00, resp[0].toInt() and 0xff, "assertion must succeed")
        assertEquals(8L, store.all()[0].signCount, "counter must advance and persist")
    }

    @Test
    fun `reset requires approval`() {
        val keys = FakeKeys()
        val c = Ctap2Core(DenyAllApprovalGate(), keys, InMemoryCredentialStore())
        assertContentEquals(Cbor.status(0x27), c.handle(byteArrayOf(0x07)))
        assertTrue(!keys.deleteAllCalled, "a denied reset must not delete anything")
    }

    // -------------------------------------------------------------- getInfo

    @Test
    fun `getInfo returns status zero then a canonical CBOR map`() {
        val resp = core().handle(byteArrayOf(0x04))
        assertEquals(0x00, resp[0].toInt() and 0xff, "first byte is the CTAP2 status")

        val reader = Cbor.Reader(resp, 1)
        val map = reader.read() as Cbor.Map
        assertTrue(reader.atEnd(), "no trailing bytes")
        // versions, aaguid, options, maxMsgSize.
        assertEquals(4, map.entries.size)
    }

    @Test
    fun `getInfo map keys are in canonical order`() {
        val resp = core().handle(byteArrayOf(0x04))
        val map = Cbor.decode(resp.copyOfRange(1, resp.size)) as Cbor.Map

        // The encoding must be byte-identical to the canonically sorted form.
        val encoded = Cbor.encode(map)
        val resorted = Cbor.encode(Cbor.Map(map.sortedEntries()))
        assertContentEquals(resorted, encoded, "getInfo map is not canonical")

        // And the order must be the length-then-lexical one.
        val keys = map.sortedEntries().map { (it.first as Cbor.Text).value }
        assertEquals(listOf("aaguid", "options", "versions", "maxMsgSize"), keys)
    }

    @Test
    fun `getInfo advertises only capabilities that are actually enforced`() {
        val resp = core().handle(byteArrayOf(0x04))
        val map = Cbor.decode(resp.copyOfRange(1, resp.size)) as Cbor.Map
        val options = map.entries
            .first { (k, _) -> k == Cbor.Text("options") }
            .second as Cbor.Map

        fun option(name: String): Long? = options.entries
            .firstOrNull { (k, _) -> k == Cbor.Text(name) }
            ?.let { (it.second as Cbor.UInt).value }

        assertEquals(0L, option("clientPin"), "clientPin must not be advertised")
        assertEquals(1L, option("rk"))
        assertEquals(1L, option("uv"))
    }

    @Test
    fun `getInfo aaguid is the unset value, not an invented vendor id`() {
        val resp = core().handle(byteArrayOf(0x04))
        val map = Cbor.decode(resp.copyOfRange(1, resp.size)) as Cbor.Map
        val aaguid = map.entries.first { (k, _) -> k == Cbor.Text("aaguid") }.second as Cbor.Bytes
        assertContentEquals(ByteArray(16), aaguid.value, "aaguid must be all zero")
    }

    @Test
    fun `getInfo reports an 8 KB max message size matching the transport cap`() {
        val resp = core().handle(byteArrayOf(0x04))
        val map = Cbor.decode(resp.copyOfRange(1, resp.size)) as Cbor.Map
        val size = map.entries
            .first { (k, _) -> k == Cbor.Text("maxMsgSize") }
            .second as Cbor.UInt
        assertEquals(8192L, size.value)
    }

    // --------------------------------------------------------------- reset

    @Test
    fun `reset clears the credential store`() {
        val store = InMemoryCredentialStore()
        store.put(
            StoredCredential(
                credentialId = byteArrayOf(1, 2, 3, 4),
                rpId = "example.com",
                userHandle = byteArrayOf(9),
                keyAlias = "grunt.cred.x",
            ),
        )
        assertEquals(1, store.all().size)

        // Reset is destructive, so it is gated on approval. An approving gate
        // is required for it to proceed.
        val keys = FakeKeys()
        val c = Ctap2Core(RecordingGate(true), keys, store)
        assertContentEquals(Cbor.status(0x00), c.handle(byteArrayOf(0x07)))
        assertEquals(0, store.all().size)
        assertTrue(keys.deleteAllCalled, "keys.deleteAll must be called")
    }
}

/**
 * A [CredentialKeys] stand-in for JVM unit tests.
 *
 * The real class talks to the Android Keystore, which does not exist off-device.
 * This records calls, and produces a signature object that really signs with a
 * throwaway EC key, so the signing path is exercised rather than mocked away.
 */
private class FakeKeys : CredentialKeys {
    val deleted = mutableListOf<String>()
    var deleteAllCalled = false
    var generated = false

    /** A real P-256 key, so `Signature.sign()` actually produces bytes. */
    private val real = java.security.KeyPairGenerator.getInstance("EC").apply {
        initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    override fun generateCredentialKey(alias: String): CredentialKey {
        generated = true
        return CredentialKey(alias, real, KeyBacking.TEE)
    }

    // Real public coordinates from the throwaway key, so the attestation path in
    // makeCredential is exercised with a genuine COSE key rather than a stub.
    //
    // `BigInteger.toByteArray()` is two's-complement, so a coordinate whose top
    // bit is set comes back 33 bytes with a leading zero. Strip it, as the real
    // `StrongBoxKeys` does, before handing the value to `CoseKey`.
    override fun publicKey(alias: String): CoseKey {
        val ec = real.public as java.security.interfaces.ECPublicKey
        return CoseKey(ec.w.affineX.toUnsignedWidth(), ec.w.affineY.toUnsignedWidth())
    }

    private fun java.math.BigInteger.toUnsignedWidth(): ByteArray {
        val raw = toByteArray()
        return if (raw.size > 32 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }

    override fun prepareSignature(alias: String, data: ByteArray) =
        java.security.Signature.getInstance("SHA256withECDSA").apply {
            initSign(real.private)
            update(data)
        }

    override fun contains(alias: String) = true

    override fun delete(alias: String) {
        deleted.add(alias)
    }

    override fun deleteAll() {
        deleteAllCalled = true
    }
}
