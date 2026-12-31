package dev.grunt.gruntd

import java.security.SecureRandom

/**
 * Encrypts and decrypts the credential file's plaintext.
 *
 * An interface so [EncryptedFileCredentialStore] can be tested on a plain JVM:
 * the shipping implementation is backed by a Keystore key, which does not exist
 * off-device, and a test can supply a trivial one.
 *
 * Implementations must be authenticated encryption. A store that could be
 * tampered with undetectably is not acceptable for credential metadata: an
 * attacker who can flip a byte should produce a decryption failure, not a
 * different credential.
 */
interface PayloadCipher {
    /** Encrypt [plaintext], returning the full on-disk payload (header included). */
    fun seal(plaintext: ByteArray): ByteArray

    /**
     * Decrypt an on-disk payload.
     *
     * @throws TamperedFileException if authentication fails, so a corrupt or
     *   edited file is never mistaken for a valid one.
     */
    fun open(payload: ByteArray): ByteArray
}

/** Thrown when the credential file fails authentication. */
class TamperedFileException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * AES-256-GCM over a random 12-byte nonce, with the header as associated data.
 *
 * The key itself is supplied by a [KeyProvider]; on device that is a
 * Keystore-backed key, and in tests it is a fixed in-memory one.
 *
 * ## File format
 *
 * ```
 * offset  size  field
 * 0       4     magic "GRNT"
 * 4       1     format version (1)
 * 5       1     KDF id (1 = Keystore-held key, no KDF)
 * 6       1     cipher id (1 = AES-256-GCM)
 * 7       1     reserved, zero
 * 8       12    GCM nonce, random per write
 * 20      4     ciphertext length, big-endian
 * 24      N     ciphertext
 * 24+N    16    GCM tag
 * ```
 *
 * Binding the header as associated data means an edit to the version, the cipher
 * id, or the declared length fails the tag rather than being reinterpreted.
 *
 * The `SecureRandom` is a second constructor parameter rather than part of the
 * primary one so that `AesGcmPayloadCipher { key }` works as a SAM-style
 * call; production never needs to supply its own randomness source.
 */
class AesGcmPayloadCipher(
    private val keyProvider: KeyProvider,
    private val random: SecureRandom,
) : PayloadCipher {

    /**
     * Construct with the platform's default randomness source.
     *
     * A secondary constructor rather than a default value, because Kotlin cannot
     * infer a SAM conversion for a lambda passed where several parameters are
     * expected. This makes `AesGcmPayloadCipher { myKey }` work.
     */
    constructor(keyProvider: KeyProvider) : this(keyProvider, SecureRandom())

    /** Supplies the 256-bit key. Never returns key bytes to the caller's log. */
    fun interface KeyProvider {
        /** The AES key for the credential file. */
        fun key(): javax.crypto.SecretKey
    }

    override fun seal(plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        val header = headerOf(nonce, plaintext.size)

        val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            keyProvider.key(),
            javax.crypto.spec.GCMParameterSpec(TAG_BITS, nonce),
        )
        cipher.updateAAD(header)

        val ciphertext = cipher.doFinal(plaintext)
        // doFinal with GCM appends the tag, so ciphertext is N + 16 bytes.
        return header + ciphertext
    }

    override fun open(payload: ByteArray): ByteArray {
        if (payload.size < HEADER_SIZE + TAG_SIZE) {
            throw TamperedFileException("credential file is too short to be valid")
        }
        if (!payload.copyOfRange(0, 4).contentEquals(MAGIC)) {
            throw TamperedFileException("credential file has the wrong magic bytes")
        }

        val version = payload[4].toInt() and 0xff
        if (version != FORMAT_VERSION) {
            throw TamperedFileException(
                "credential file format version $version is not supported (expected $FORMAT_VERSION)",
            )
        }
        val cipherId = payload[6].toInt() and 0xff
        if (cipherId != CIPHER_AES_GCM) {
            throw TamperedFileException("credential file uses unknown cipher id $cipherId")
        }

        val declaredLen = readInt(payload, 20)
        val actualLen = payload.size - HEADER_SIZE - TAG_SIZE
        if (declaredLen != actualLen) {
            throw TamperedFileException(
                "credential file declares $declaredLen ciphertext bytes but holds $actualLen",
            )
        }

        val nonce = payload.copyOfRange(8, 8 + NONCE_SIZE)
        val header = payload.copyOfRange(0, HEADER_SIZE)
        val body = payload.copyOfRange(HEADER_SIZE, payload.size)

        val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            keyProvider.key(),
            javax.crypto.spec.GCMParameterSpec(TAG_BITS, nonce),
        )
        cipher.updateAAD(header)

        return try {
            cipher.doFinal(body)
        } catch (e: javax.crypto.AEADBadTagException) {
            // Wrong key, or the file was edited. Either way it is not usable,
            // and must never be treated as an empty store.
            throw TamperedFileException("credential file failed authentication", e)
        } catch (e: javax.crypto.BadPaddingException) {
            throw TamperedFileException("credential file failed authentication", e)
        }
    }

    private fun headerOf(nonce: ByteArray, plaintextLen: Int): ByteArray {
        val header = ByteArray(HEADER_SIZE)
        MAGIC.copyInto(header, 0)
        header[4] = FORMAT_VERSION.toByte()
        header[5] = KDF_KEYSTORE.toByte()
        header[6] = CIPHER_AES_GCM.toByte()
        header[7] = 0
        nonce.copyInto(header, 8)
        writeInt(header, 20, plaintextLen)
        return header
    }

    private fun readInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 24) or
            ((b[at + 1].toInt() and 0xff) shl 16) or
            ((b[at + 2].toInt() and 0xff) shl 8) or
            (b[at + 3].toInt() and 0xff)

    private fun writeInt(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    companion object {
        val MAGIC = byteArrayOf('G'.code.toByte(), 'R'.code.toByte(), 'N'.code.toByte(), 'T'.code.toByte())
        const val FORMAT_VERSION = 1
        const val KDF_KEYSTORE = 1
        const val CIPHER_AES_GCM = 1
        const val NONCE_SIZE = 12
        const val TAG_BITS = 128
        const val TAG_SIZE = 16
        const val HEADER_SIZE = 24
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
