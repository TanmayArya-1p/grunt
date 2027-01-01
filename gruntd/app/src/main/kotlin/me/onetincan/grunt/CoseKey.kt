package me.onetincan.grunt

/**
 * A COSE_Key for ES256 (ECDSA over P-256 with SHA-256), per RFC 9052 §7.
 *
 * This is the public key carried in the attested credential data of a
 * `makeCredential` response. It is deliberately a separate type from the
 * Keystore's `ECPublicKey`: what goes on the wire is the COSE encoding, not the
 * JCE form, and keeping the two apart means the encoder is testable with no
 * Android and no Keystore.
 *
 * ## The field numbers are an interface, not a preference
 *
 * The integer labels below are fixed by RFC 9052 and repeated in CTAP 2.1 as
 * the authenticated `credentialPublicKey`. A wrong number produces an
 * attestation that some RPs parse and then reject at verification, which is
 * slower to debug than an outright failure. They are written out here so the
 * next reader does not have to look them up:
 *
 * | label | field | ES256 value |
 * | --- | --- | --- |
 * | `1`  | kty (key type)  | `2` (EC2) |
 * | `3`  | alg (algorithm) | `-7` (ES256) |
 * | `-1` | crv (curve)     | `1` (P-256) |
 * | `-2` | x               | 32 bytes |
 * | `-3` | y               | 32 bytes |
 *
 * ## Canonical encoding
 *
 * [encode] emits canonical CBOR: a map with integer keys, sorted by encoded key
 * length and then byte-wise lexically. Since `1` and `3` encode in one byte
 * while `-1`, `-2` and `-3` need two, the required order is
 * `1, 3, -1, -2, -3`. `Cbor.Map` performs that sort; the test suite pins it,
 * because a non-canonical COSE map is exactly the bug Chrome caught on the
 * Rust side.
 */
data class CoseKey(val x: ByteArray, val y: ByteArray) {

    init {
        require(x.size <= COORDINATE_BYTES) {
            "COSE x coordinate is ${x.size} bytes; P-256 coordinates are at most $COORDINATE_BYTES"
        }
        require(y.size <= COORDINATE_BYTES) {
            "COSE y coordinate is ${y.size} bytes; P-256 coordinates are at most $COORDINATE_BYTES"
        }
    }

    /** The x coordinate, left-padded to exactly 32 bytes, big-endian. */
    val paddedX: ByteArray get() = x.leftPadToCoordinate()

    /** The y coordinate, left-padded to exactly 32 bytes, big-endian. */
    val paddedY: ByteArray get() = y.leftPadToCoordinate()

    /**
     * Canonical CBOR for `{1: 2, 3: -7, -1: 1, -2: x, -3: y}`.
     *
     * The entries are listed in their canonical order for readability; `Cbor.Map`
     * re-sorts by encoded key, so this stays correct even if the list is
     * reordered when a field is added.
     */
    fun encode(): ByteArray = Cbor.encode(
        Cbor.Map(
            Cbor.UInt(KTY.toLong()) to Cbor.UInt(EC2.toLong()),
            Cbor.UInt(ALG.toLong()) to Cbor.NInt(ES256.toLong()),
            Cbor.NInt(CRV.toLong()) to Cbor.UInt(P256.toLong()),
            Cbor.NInt(X.toLong()) to Cbor.Bytes(paddedX),
            Cbor.NInt(Y.toLong()) to Cbor.Bytes(paddedY),
        ),
    )

    /**
     * Coordinates are unsigned big-endian, and `ByteArray` has identity
     * equality, so a data class's generated `equals` would compare by reference
     * for the two arrays. Compare on content instead.
     */
    override fun equals(other: Any?): Boolean =
        other is CoseKey && x.contentEquals(other.x) && y.contentEquals(other.y)

    override fun hashCode(): Int = 31 * x.contentHashCode() + y.contentHashCode()

    companion object {
        /** COSE label for the key type. */
        const val KTY = 1

        /** COSE label for the algorithm. */
        const val ALG = 3

        /** COSE label for the curve. */
        const val CRV = -1

        /** COSE label for the x coordinate. */
        const val X = -2

        /** COSE label for the y coordinate. */
        const val Y = -3

        /** kty value for a two-coordinate elliptic curve key. */
        const val EC2 = 2

        /** alg value for ECDSA with P-256 and SHA-256. */
        const val ES256 = -7

        /** crv value for NIST P-256 (secp256r1). */
        const val P256 = 1

        /** P-256 field elements are 256 bits. */
        const val COORDINATE_BYTES = 32

        /**
         * Left-pad a big-endian coordinate to exactly 32 bytes.
         *
         * The platform may hand back a shorter array: `BigInteger.toByteArray()`
         * drops leading zero bytes, and `ECPoint` coordinates are not
         * fixed-width. The COSE representation is fixed-width, so pad rather
         * than copy. Over-long input is a caller bug and is rejected in the
         * constructor, not truncated here, since truncation would silently
         * change the key.
         */
        private fun ByteArray.leftPadToCoordinate(): ByteArray {
            if (size == COORDINATE_BYTES) return copyOf()
            require(size < COORDINATE_BYTES) {
                "coordinate is $size bytes; $COORDINATE_BYTES expected at most"
            }
            return ByteArray(COORDINATE_BYTES - size) + this
        }
    }
}
