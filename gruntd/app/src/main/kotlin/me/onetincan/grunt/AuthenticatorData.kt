package me.onetincan.grunt

import java.security.MessageDigest

/**
 * CTAP 2.1 authenticator data.
 *
 * The structure the authenticator signs over, and the one an RP parses to
 * decide whether a credential is genuine. Layout, from §6.1:
 *
 * ```
 * offset  size  field
 * 0       32    rpIdHash  = SHA-256(rpId)
 * 32      1     flags
 * 33      4     signCount, big-endian
 * 37      ...   attestedCredentialData, only when the AT flag is set
 * ...     ...   extensions, only when the ED flag is set
 * ```
 *
 * `attestedCredentialData` is:
 * ```
 * 16      aaguid
 * 2       credentialIdLength, big-endian
 * N       credentialId
 * M       credentialPublicKey, COSE-encoded
 * ```
 *
 * Getting an offset wrong here produces a signature that verifies locally and
 * fails at the RP, so the layout is written out rather than computed.
 */
object AuthenticatorData {

    const val RP_ID_HASH_SIZE = 32
    const val HEADER_SIZE = 37

    /**
     * Build authenticator data.
     *
     * @param rpId the relying party id, hashed here. Hashing in one place means
     *   a caller cannot forget to.
     * @param flags the flag byte; use [Ctap2Core]'s `flagsFor` to build it.
     * @param signCount the signature counter for this assertion.
     * @param aaguid required when `flags` has AT set, ignored otherwise.
     * @param credentialId required when `flags` has AT set, ignored otherwise.
     * @param cosePublicKey required when `flags` has AT set, ignored otherwise.
     */
    fun build(
        rpId: String,
        flags: Int,
        signCount: Long,
        aaguid: ByteArray?,
        credentialId: ByteArray?,
        cosePublicKey: ByteArray?,
    ): ByteArray {
        val attested = (flags and Ctap2Core.FLAG_AT) != 0

        var out = ByteArray(HEADER_SIZE)
        sha256(rpId.encodeToByteArray()).copyInto(out, 0)
        out[32] = flags.toByte()
        // Sign count is 32-bit big-endian, not 64. Values above 2^32-1 wrap,
        // which is what the spec says and what RPs expect.
        writeUInt32(out, 33, signCount)

        if (!attested) {
            require(aaguid == null && credentialId == null && cosePublicKey == null) {
                "attested credential data supplied without the AT flag"
            }
            return out
        }

        val aaguidBytes = requireNotNull(aaguid) { "AT flag set but no aaguid" }
        val id = requireNotNull(credentialId) { "AT flag set but no credential id" }
        val key = requireNotNull(cosePublicKey) { "AT flag set but no public key" }
        require(aaguidBytes.size == 16) { "aaguid must be 16 bytes, got ${aaguidBytes.size}" }
        require(id.size <= 1023) { "credential id exceeds the 1023-byte limit" }

        val attestedData = ByteArray(16 + 2 + id.size + key.size)
        aaguidBytes.copyInto(attestedData, 0)
        attestedData[16] = ((id.size ushr 8) and 0xff).toByte()
        attestedData[17] = (id.size and 0xff).toByte()
        id.copyInto(attestedData, 18)
        key.copyInto(attestedData, 18 + id.size)

        out += attestedData
        return out
    }

    /** SHA-256, which is the only hash CTAP2 uses here. */
    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    private fun writeUInt32(b: ByteArray, at: Int, v: Long) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }
}
