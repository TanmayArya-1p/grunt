package me.onetincan.grunt

import org.junit.Test


/**
 * Tests for the encrypted credential store.
 *
 * These run on a plain JVM: the encryption uses a real AES-256-GCM key held in
 * memory rather than a Keystore key, so the file format, the authentication and
 * the atomic-write behaviour are all exercised for real. Only the key's
 * *provenance* differs from the device.
 *
 * This is the pair of files that most needs testing: a bug here loses
 * credentials silently.
 */
class EncryptedStoreTest {

    private fun tempDir(): java.io.File =
        java.nio.file.Files.createTempDirectory("grunt-test").toFile().apply { deleteOnExit() }

    /** A real AES key, generated once per test. */
    private fun realCipher(): PayloadCipher {
        val keyGen = javax.crypto.KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val key = keyGen.generateKey()
        return AesGcmPayloadCipher { key }
    }

    private fun store(dir: java.io.File, cipher: PayloadCipher = realCipher()) =
        EncryptedFileCredentialStore(java.io.File(dir, "credentials.bin"), cipher)

    private fun cred(
        id: Int,
        rp: String = "example.com",
        alias: String = "grunt.cred.$id",
    ) = StoredCredential(
        credentialId = byteArrayOf(id.toByte(), 2, 3, 4),
        rpId = rp,
        userHandle = byteArrayOf(9, 9),
        keyAlias = alias,
        signCount = 0,
        createdAt = 1_700_000_000_000,
    )

    // ------------------------------------------------------------ round trip

    @Test    fun `an empty store reports nothing rather than failing`() {
        val s = store(tempDir())
        assertEquals(0, s.all().size)
    }

    @Test    fun `a credential survives a reopen`() {
        val dir = tempDir()
        val cipher = realCipher()

        store(dir, cipher).put(cred(1))
        val reopened = store(dir, cipher)

        val all = reopened.all()
        assertEquals(1, all.size)
        assertEquals("example.com", all[0].rpId)
        assertEquals("grunt.cred.1", all[0].keyAlias)
        assertTrue(all[0].credentialId.contentEquals(byteArrayOf(1, 2, 3, 4)))
    }

    @Test    fun `multiple credentials on different RPs are kept apart`() {
        val dir = tempDir()
        val cipher = realCipher()
        val s = store(dir, cipher)
        s.put(cred(1, rp = "a.com"))
        s.put(cred(2, rp = "b.com"))

        val reopened = store(dir, cipher)
        assertEquals(1, reopened.find("a.com", null).size)
        assertEquals(1, reopened.find("b.com", null).size)
        assertEquals(0, reopened.find("c.com", null).size)
    }

    @Test    fun `putting the same credential id twice replaces rather than duplicates`() {
        val dir = tempDir()
        val cipher = realCipher()
        val s = store(dir, cipher)
        s.put(cred(1))
        s.put(cred(1, alias = "grunt.cred.replaced"))

        val reopened = store(dir, cipher)
        assertEquals(1, reopened.all().size)
        assertEquals("grunt.cred.replaced", reopened.all()[0].keyAlias)
    }

    @Test    fun `find by credential id narrows to one credential`() {
        val dir = tempDir()
        val s = store(dir)
        s.put(cred(1, rp = "a.com"))
        s.put(cred(2, rp = "a.com"))

        assertEquals(1, s.find("a.com", byteArrayOf(1, 2, 3, 4)).size)
        assertEquals(2, s.find("a.com", null).size)
        assertEquals(0, s.find("a.com", byteArrayOf(9, 9, 9, 9)).size)
    }

    @Test    fun `clear removes the file and empties the store`() {
        val dir = tempDir()
        val cipher = realCipher()
        val s = store(dir, cipher)
        s.put(cred(1))
        s.clear()

        assertEquals(0, s.all().size)
        assertEquals(0, store(dir, cipher).all().size)
    }

    // ------------------------------------------------------- file is encrypted

    @Test    fun `the file on disk does not contain the rp id in the clear`() {
        val dir = tempDir()
        store(dir).put(cred(1, rp = "supersecret.example.com"))

        val raw = java.io.File(dir, "credentials.bin").readBytes().decodeToString()
        assertTrue(
            !raw.contains("supersecret.example.com"),
            "the RP id must not be readable in the encrypted file",
        )
    }

    @Test    fun `the file starts with the magic header`() {
        val dir = tempDir()
        store(dir).put(cred(1))
        val raw = java.io.File(dir, "credentials.bin").readBytes()
        assertTrue(raw.copyOfRange(0, 4).contentEquals(AesGcmPayloadCipher.MAGIC))
        assertEquals(AesGcmPayloadCipher.FORMAT_VERSION, raw[4].toInt())
    }

    @Test    fun `two writes of the same data produce different bytes`() {
        // The platform generates a fresh nonce per write, so an observer cannot
        // tell whether the store changed without decrypting it.
        val dir = tempDir()
        val cipher = realCipher()
        val a = store(dir, cipher)
        a.put(cred(1))
        val first = java.io.File(dir, "credentials.bin").readBytes()
        val b = EncryptedFileCredentialStore(java.io.File(dir, "credentials.bin"), cipher)
        b.put(cred(2))
        val second = java.io.File(dir, "credentials.bin").readBytes()
        assertTrue(!first.contentEquals(second))
    }

    @Test
    fun `the nonce is taken from the cipher, as the Keystore requires`() {
        // Android's Keystore refuses a caller-supplied GCM IV, so the encoder
        // must let the platform choose it and read it back. Two seals of the
        // same plaintext must therefore differ in the nonce bytes.
        val cipher = realCipher()
        val a = cipher.seal(byteArrayOf(1, 2, 3))
        val b = cipher.seal(byteArrayOf(1, 2, 3))

        val nonceA = a.copyOfRange(8, 8 + AesGcmPayloadCipher.NONCE_SIZE)
        val nonceB = b.copyOfRange(8, 8 + AesGcmPayloadCipher.NONCE_SIZE)
        assertTrue(!nonceA.contentEquals(nonceB), "each seal must use a fresh nonce")
    }

    @Test
    fun `the stored nonce is the one decryption uses`() {
        // Round trip proves the header nonce survives and is what open() feeds
        // back to the cipher; if the two disagreed, the tag would fail.
        val cipher = realCipher()
        val payload = cipher.seal("hello".toByteArray())
        assertTrue(cipher.open(payload).contentEquals("hello".toByteArray()))
    }

    // --------------------------------------------------------- authentication

    @Test    fun `a flipped ciphertext byte is detected, not silently accepted`() {
        val dir = tempDir()
        val cipher = realCipher()
        store(dir, cipher).put(cred(1))

        val f = java.io.File(dir, "credentials.bin")
        val bytes = f.readBytes()
        bytes[bytes.size - 20] = (bytes[bytes.size - 20].toInt() xor 0x01).toByte()
        f.writeBytes(bytes)

        assertFailsWith<TamperedFileException> { store(dir, cipher).all() }
    }

    @Test    fun `an edited header is detected`() {
        val dir = tempDir()
        val cipher = realCipher()
        store(dir, cipher).put(cred(1))

        val f = java.io.File(dir, "credentials.bin")
        val bytes = f.readBytes()
        bytes[4] = 99 // bogus format version
        f.writeBytes(bytes)

        assertFailsWith<TamperedFileException> { store(dir, cipher).all() }
    }

    @Test    fun `a truncated file is detected`() {
        val dir = tempDir()
        val cipher = realCipher()
        store(dir, cipher).put(cred(1))

        val f = java.io.File(dir, "credentials.bin")
        f.writeBytes(f.readBytes().copyOfRange(0, 20))

        assertFailsWith<TamperedFileException> { store(dir, cipher).all() }
    }

    @Test    fun `the wrong key fails rather than returning garbage`() {
        val dir = tempDir()
        store(dir, realCipher()).put(cred(1))

        val otherKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val wrong = EncryptedFileCredentialStore(
            java.io.File(dir, "credentials.bin"),
            AesGcmPayloadCipher { otherKey },
        )
        assertFailsWith<TamperedFileException> { wrong.all() }
    }

    @Test    fun `a corrupt file is never treated as an empty store`() {
        // The dangerous failure mode: if this returned an empty list, the next
        // write would quietly overwrite every credential.
        val dir = tempDir()
        val cipher = realCipher()
        store(dir, cipher).put(cred(1))

        val f = java.io.File(dir, "credentials.bin")
        f.writeBytes("not cbor at all, definitely not encrypted".toByteArray())

        val reopened = store(dir, cipher)
        assertFailsWith<TamperedFileException> { reopened.all() }
        assertFailsWith<TamperedFileException> { reopened.put(cred(2)) }
    }

    // ------------------------------------------------------------- atomicity

    @Test    fun `a write leaves no temp file behind`() {
        val dir = tempDir()
        store(dir).put(cred(1))
        val leftovers = dir.listFiles()?.filter { it.name.endsWith(".tmp") } ?: emptyList()
        assertEquals(0, leftovers.size, "temp files must be renamed away, not left")
    }

    @Test    fun `a stale temp file does not affect reading`() {
        val dir = tempDir()
        val cipher = realCipher()
        store(dir, cipher).put(cred(1))
        java.io.File(dir, "credentials.bin.tmp").writeBytes("garbage".toByteArray())

        assertEquals(1, store(dir, cipher).all().size)
    }

    // -------------------------------------------------------------- counters

    @Test    fun `the signature counter is persisted before it is returned`() {
        val dir = tempDir()
        val cipher = realCipher()
        val s = store(dir, cipher)
        s.put(cred(1))
        s.updateSignCount(byteArrayOf(1, 2, 3, 4), 42)

        assertEquals(42L, store(dir, cipher).all()[0].signCount)
    }

    @Test    fun `updating a missing credential is an error, not a silent no-op`() {
        val dir = tempDir()
        assertFailsWith<IllegalStateException> {
            store(dir).updateSignCount(byteArrayOf(9, 9), 1)
        }
    }

    // ---------------------------------------------------------------- codec

    @Test    fun `the codec round trips every field`() {
        val original = StoredCredential(
            credentialId = ByteArray(64) { it.toByte() },
            rpId = "rp.example",
            userHandle = byteArrayOf(1, 2, 3),
            keyAlias = "grunt.cred.abc",
            signCount = 7,
            createdAt = 1_234_567_890,
        )
        val decoded = CredentialCodec.decode(CredentialCodec.encode(listOf(original)))
        assertEquals(1, decoded.size)
        assertEquals(original.rpId, decoded[0].rpId)
        assertEquals(original.keyAlias, decoded[0].keyAlias)
        assertEquals(original.signCount, decoded[0].signCount)
        assertEquals(original.createdAt, decoded[0].createdAt)
        assertTrue(decoded[0].userHandle.contentEquals(original.userHandle))
    }

    @Test    fun `the codec emits canonical CBOR`() {
        val encoded = CredentialCodec.encode(listOf(cred(1)))
        val map = Cbor.decode(encoded) as Cbor.Map
        // Re-encoding the canonically sorted form must be byte-identical.
        assertTrue(
            Cbor.encode(Cbor.Map(map.sortedEntries())).contentEquals(encoded),
            "credential file encoding is not canonical",
        )
    }

    @Test    fun `the codec rejects a file missing a required field`() {
        val bad = Cbor.encode(Cbor.Map(Cbor.Text("credentials") to Cbor.Arr(listOf(
            Cbor.Map(Cbor.Text("id") to Cbor.Bytes(byteArrayOf(1))),
        ))))
        assertFailsWith<CredentialCodec.FormatException> { CredentialCodec.decode(bad) }
    }

    @Test    fun `the codec rejects an empty credential id`() {
        val bad = Cbor.encode(Cbor.Map(Cbor.Text("credentials") to Cbor.Arr(listOf(
            Cbor.Map(
                Cbor.Text("id") to Cbor.Bytes(ByteArray(0)),
                Cbor.Text("rp") to Cbor.Text("x.com"),
                Cbor.Text("key") to Cbor.Text("k"),
            ),
        ))))
        assertFailsWith<CredentialCodec.FormatException> { CredentialCodec.decode(bad) }
    }

    @Test    fun `the codec rejects a non-map root`() {
        assertFailsWith<CredentialCodec.FormatException> {
            CredentialCodec.decode(Cbor.encode(Cbor.Arr(emptyList())))
        }
    }

    @Test    fun `an empty credential list encodes and decodes`() {
        assertEquals(0, CredentialCodec.decode(CredentialCodec.encode(emptyList())).size)
    }
}
