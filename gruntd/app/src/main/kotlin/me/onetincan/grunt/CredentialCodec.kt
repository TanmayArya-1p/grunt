package me.onetincan.grunt

/**
 * Encoding of the credential file's plaintext.
 *
 * The plaintext is canonical CBOR, so the same rules that apply on the wire
 * apply to the file: map keys sorted by encoded length then lexically. It is
 * separate from [Cbor] so the storage format can change without touching the
 * codec, and separable from encryption so the format is testable without a
 * Keystore.
 *
 * ```
 * {
 *   "credentials": [
 *     { "id": bytes, "rp": text, "user": bytes,
 *       "key": text, "count": uint, "created": uint }
 *   ]
 * }
 * ```
 *
 * Field names are short because the file is tiny and read whole; there is no
 * benefit to longer names and they cost bytes on every write.
 */
object CredentialCodec {

    /** Thrown when the plaintext is not a valid credential file. */
    class FormatException(message: String) : Exception(message)

    private const val FIELD_CREDENTIALS = "credentials"
    private const val KEY_ID = "id"
    private const val KEY_RP = "rp"
    private const val KEY_USER = "user"
    private const val KEY_ALIAS = "key"
    private const val KEY_COUNT = "count"
    private const val KEY_CREATED = "created"

    /** Encode credentials to canonical CBOR. */
    fun encode(credentials: List<StoredCredential>): ByteArray {
        val items = credentials.map { c ->
            Cbor.Map(
                Cbor.Text(KEY_ID) to Cbor.Bytes(c.credentialId),
                Cbor.Text(KEY_RP) to Cbor.Text(c.rpId),
                Cbor.Text(KEY_USER) to Cbor.Bytes(c.userHandle),
                Cbor.Text(KEY_ALIAS) to Cbor.Text(c.keyAlias),
                Cbor.Text(KEY_COUNT) to Cbor.UInt(c.signCount),
                Cbor.Text(KEY_CREATED) to Cbor.UInt(c.createdAt),
            )
        }
        return Cbor.encode(
            Cbor.Map(Cbor.Text(FIELD_CREDENTIALS) to Cbor.Arr(items)),
        )
    }

    /**
     * Decode credentials from CBOR.
     *
     * Strict on purpose: an unknown field or a wrong type is an error rather
     * than something to skip. A lenient reader would silently drop credentials
     * written by a future version, which looks like data loss to the user and
     * is worse than refusing to start.
     */
    fun decode(bytes: ByteArray): List<StoredCredential> {
        val root = try {
            Cbor.decode(bytes)
        } catch (e: Cbor.DecodeException) {
            throw FormatException("credential file is not valid CBOR: ${e.message}")
        }

        val map = root as? Cbor.Map ?: throw FormatException("credential file root is not a map")
        val list = map.entries
            .firstOrNull { (k, _) -> k is Cbor.Text && k.value == FIELD_CREDENTIALS }
            ?.second as? Cbor.Arr
            ?: throw FormatException("credential file has no '$FIELD_CREDENTIALS' array")

        return list.items.mapIndexed { i, item -> decodeCredential(i, item) }
    }

    private fun decodeCredential(index: Int, item: Cbor.Value): StoredCredential {
        val map = item as? Cbor.Map
            ?: throw FormatException("credential $index is not a map")

        fun field(name: String): Cbor.Value =
            map.entries.firstOrNull { (k, _) -> k is Cbor.Text && k.value == name }?.second
                ?: throw FormatException("credential $index has no '$name' field")

        val id = (field(KEY_ID) as? Cbor.Bytes)?.value
            ?: throw FormatException("credential $index: '$KEY_ID' is not a byte string")
        if (id.isEmpty()) throw FormatException("credential $index: '$KEY_ID' is empty")

        val rp = (field(KEY_RP) as? Cbor.Text)?.value
            ?: throw FormatException("credential $index: '$KEY_RP' is not text")
        if (rp.isEmpty()) throw FormatException("credential $index: '$KEY_RP' is empty")

        return StoredCredential(
            credentialId = id,
            rpId = rp,
            userHandle = (field(KEY_USER) as? Cbor.Bytes)?.value ?: ByteArray(0),
            keyAlias = (field(KEY_ALIAS) as? Cbor.Text)?.value
                ?: throw FormatException("credential $index: '$KEY_ALIAS' is not text"),
            signCount = (field(KEY_COUNT) as? Cbor.UInt)?.value
                ?: throw FormatException("credential $index: '$KEY_COUNT' is not an integer"),
            createdAt = (field(KEY_CREATED) as? Cbor.UInt)?.value ?: 0,
        )
    }
}
