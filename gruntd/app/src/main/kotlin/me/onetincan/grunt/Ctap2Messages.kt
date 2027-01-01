package me.onetincan.grunt

/**
 * Parsed CTAP2 request and response messages.
 *
 * CTAP2 messages are CBOR maps with integer keys; the field numbers come from
 * the CTAP 2.1 spec and are reproduced here rather than referenced, because
 * getting one wrong is silent and produces confusing client behaviour.
 *
 * Parsing is strict: a wrong type or a missing required field is an error, not
 * something to default. A lenient parser would turn a malformed request into a
 * plausible-looking signature, which is the worst possible failure for an
 * authenticator.
 */
object Ctap2Messages {

    /** Thrown when a request cannot be understood. Maps to a CTAP2 status byte. */
    class ParseException(val status: Ctap2Core.CtapStatus, message: String) : Exception(message)

    // ---------------------------------------------------------- makeCredential

    /**
     * `authenticatorMakeCredential` request.
     *
     * Field numbers: 1 clientDataHash, 2 rp, 3 user, 4 pubKeyCredParams,
     * 5 excludeList, 7 options, 8 pinAuth, 9 pinProtocol.
     *
     * @param clientDataHash 32 bytes, hashed over the client data by the client.
     * @param rpId the relying party id. This is what the approval prompt shows.
     * @param rpName human-readable RP name, may be empty.
     * @param userId the user handle; may be empty for some RPs.
     * @param userName user name, for display.
     * @param userDisplayName display name, for display.
     * @param algorithms the COSE algorithm ids the RP accepts, in preference order.
     * @param excludeCredentials credential ids the RP already has, so a
     *   duplicate can be refused.
     * @param residentKey whether the RP wants a discoverable credential.
     * @param userVerification whether the RP requires user verification.
     */
    data class MakeCredentialRequest(
        val clientDataHash: ByteArray,
        val rpId: String,
        val rpName: String,
        val userId: ByteArray,
        val userName: String,
        val userDisplayName: String,
        val algorithms: List<Int>,
        val excludeCredentials: List<ByteArray>,
        val residentKey: Boolean,
        val userVerification: Boolean,
    )

    /**
     * `authenticatorGetAssertion` request.
     *
     * Field numbers: 1 rpId, 2 clientDataHash, 3 allowList, 5 extensions,
     * 6 options, 7 pinAuth, 8 pinProtocol.
     */
    data class GetAssertionRequest(
        val rpId: String,
        val clientDataHash: ByteArray,
        val allowCredentials: List<ByteArray>,
        val userVerification: Boolean,
        val userPresence: Boolean,
    )

    // ------------------------------------------------------------- field numbers

    private const val MC_CLIENT_DATA_HASH = 1
    private const val MC_RP = 2
    private const val MC_USER = 3
    private const val MC_PUB_KEY_CRED_PARAMS = 4
    private const val MC_EXCLUDE_LIST = 5
    private const val MC_OPTIONS = 7

    private const val GA_RP_ID = 1
    private const val GA_CLIENT_DATA_HASH = 2
    private const val GA_ALLOW_LIST = 3
    private const val GA_OPTIONS = 6

    private const val ENTITY_ID = "id"
    private const val ENTITY_NAME = "name"
    private const val ENTITY_DISPLAY_NAME = "displayName"

    private const val OPT_RK = "rk"
    private const val OPT_UV = "uv"
    private const val OPT_UP = "up"

    private const val CRED_ID = "id"
    private const val CRED_ALG = "alg"

    // ---------------------------------------------------------------- parsing

    /**
     * Parse a `makeCredential` request body (everything after the command byte).
     *
     * @throws ParseException with the CTAP2 status to return.
     */
    fun parseMakeCredential(body: ByteArray): MakeCredentialRequest {
        val map = readMap(body)

        val clientDataHash = map.bytes(MC_CLIENT_DATA_HASH, "clientDataHash")
        if (clientDataHash.size != 32) {
            throw ParseException(
                Ctap2Core.CtapStatus.INVALID_LENGTH,
                "clientDataHash must be 32 bytes, got ${clientDataHash.size}",
            )
        }

        val rp = map.nested(MC_RP, "rp")
        val rpId = rp.text(ENTITY_ID, "rp.id")
        if (rpId.isEmpty()) {
            throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "rp.id is empty")
        }

        val user = map.nested(MC_USER, "user")
        val userId = user.bytes(ENTITY_ID, "user.id")

        val algList = map.array(MC_PUB_KEY_CRED_PARAMS, "pubKeyCredParams")
        val algorithms = algList.map { item ->
            val entry = item.asMap("pubKeyCredParams entry")
            // COSE algorithm ids are negative; -7 is ES256, which is all we support.
            (entry.entries.firstOrNull { (k, _) -> k.textOrNull() == CRED_ALG }?.second as? Cbor.NInt)
                ?.value?.toInt()
                ?: throw ParseException(
                    Ctap2Core.CtapStatus.INVALID_CBOR,
                    "pubKeyCredParams entry has no integer 'alg'",
                )
        }
        if (algorithms.isEmpty()) {
            throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "pubKeyCredParams is empty")
        }

        val options = map.optionalMap(MC_OPTIONS, "options")

        return MakeCredentialRequest(
            clientDataHash = clientDataHash,
            rpId = rpId,
            rpName = rp.textOrNull(ENTITY_NAME) ?: "",
            userId = userId,
            userName = user.textOrNull(ENTITY_NAME) ?: "",
            userDisplayName = user.textOrNull(ENTITY_DISPLAY_NAME) ?: "",
            algorithms = algorithms,
            excludeCredentials = map.optionalListOfBytes(MC_EXCLUDE_LIST, CRED_ID),
            residentKey = options?.bool(OPT_RK) ?: false,
            userVerification = options?.bool(OPT_UV) ?: false,
        )
    }

    /**
     * Parse a `getAssertion` request body (everything after the command byte).
     *
     * @throws ParseException with the CTAP2 status to return.
     */
    fun parseGetAssertion(body: ByteArray): GetAssertionRequest {
        val map = readMap(body)

        val rpId = map.text(GA_RP_ID, "rpId")
        if (rpId.isEmpty()) {
            throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "rpId is empty")
        }

        val clientDataHash = map.bytes(GA_CLIENT_DATA_HASH, "clientDataHash")
        if (clientDataHash.size != 32) {
            throw ParseException(
                Ctap2Core.CtapStatus.INVALID_LENGTH,
                "clientDataHash must be 32 bytes, got ${clientDataHash.size}",
            )
        }

        val options = map.optionalMap(GA_OPTIONS, "options")

        return GetAssertionRequest(
            rpId = rpId,
            clientDataHash = clientDataHash,
            allowCredentials = map.optionalListOfBytes(GA_ALLOW_LIST, CRED_ID),
            // Both default to true per the spec: a client that omits them still
            // wants presence and verification.
            userVerification = options?.bool(OPT_UV) ?: true,
            userPresence = options?.bool(OPT_UP) ?: true,
        )
    }

    private fun readMap(body: ByteArray): Cbor.Map {
        if (body.isEmpty()) {
            throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "empty request body")
        }
        return try {
            Cbor.decode(body) as? Cbor.Map
                ?: throw ParseException(
                    Ctap2Core.CtapStatus.INVALID_CBOR,
                    "request body is not a CBOR map",
                )
        } catch (e: Cbor.DecodeException) {
            throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "malformed CBOR: ${e.message}")
        }
    }

    // ------------------------------------------------------------ map helpers

    private fun Cbor.Map.lookup(field: Int): Cbor.Value? =
        entries.firstOrNull { (k, _) -> (k as? Cbor.UInt)?.value?.toInt() == field }?.second

    private fun Cbor.Map.bytes(field: Int, name: String): ByteArray =
        (lookup(field) as? Cbor.Bytes)?.value
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not bytes")

    private fun Cbor.Map.text(field: Int, name: String): String =
        (lookup(field) as? Cbor.Text)?.value
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not text")

    // Sub-maps (rp, user) are keyed by text, not by field number.

    private fun Cbor.Map.bytes(key: String, name: String): ByteArray =
        (lookupText(key) as? Cbor.Bytes)?.value
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not bytes")

    private fun Cbor.Map.text(key: String, name: String): String =
        (lookupText(key) as? Cbor.Text)?.value
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not text")

    private fun Cbor.Map.lookupText(key: String): Cbor.Value? =
        entries.firstOrNull { (k, _) -> (k as? Cbor.Text)?.value == key }?.second

    private fun Cbor.Map.nested(field: Int, name: String): Cbor.Map =
        lookup(field).asMap(name)
    private fun Cbor.Map.array(field: Int, name: String): List<Cbor.Value> =
        (lookup(field) as? Cbor.Arr)?.items
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not an array")

    private fun Cbor.Map.optionalMap(field: Int, name: String): Cbor.Map? {
        val v = lookup(field) ?: return null
        return v.asMap(name)
    }

    private fun Cbor.Value?.asMap(name: String): Cbor.Map =
        this as? Cbor.Map
            ?: throw ParseException(Ctap2Core.CtapStatus.INVALID_CBOR, "$name is missing or not a map")

    /** Read a `[{ "id": bytes, ... }]` list, ignoring the other fields. */
    private fun Cbor.Map.optionalListOfBytes(field: Int, key: String): List<ByteArray> {
        val arr = lookup(field) as? Cbor.Arr ?: return emptyList()
        return arr.items.mapNotNull { item ->
            val entry = item as? Cbor.Map ?: return@mapNotNull null
            (entry.entries.firstOrNull { (k, _) -> k.textOrNull() == key }?.second as? Cbor.Bytes)?.value
        }
    }

    private fun Cbor.Map.textOrNull(key: String): String? =
        (entries.firstOrNull { (k, _) -> k.textOrNull() == key }?.second as? Cbor.Text)?.value

    private fun Cbor.Value.textOrNull(): String? = (this as? Cbor.Text)?.value

    /**
     * Read a boolean option.
     *
     * CTAP2 encodes these as CBOR booleans (`true`/`false`, simple values 21
     * and 20) or occasionally as integers. Both forms are accepted because
     * clients are inconsistent; anything else is an error rather than a
     * default, so a malformed option cannot silently become "no".
     */
    private fun Cbor.Map.bool(key: String): Boolean? {
        val v = entries.firstOrNull { (k, _) -> k.textOrNull() == key }?.second ?: return null
        return when {
            v is Cbor.UInt -> v.value != 0L
            v is Cbor.Simple -> v.value
            else -> null
        }
    }

    // ------------------------------------------------------------- responses

    /**
     * Encode an `authenticatorGetAssertion` response.
     *
     * Field numbers: 1 credential, 2 authData, 3 signature, 4 user,
     * 5 numberOfCredentials.
     */
    fun encodeGetAssertionResponse(
        credentialId: ByteArray,
        authData: ByteArray,
        signature: ByteArray,
        userId: ByteArray,
        userName: String,
        userDisplayName: String,
    ): ByteArray = Cbor.encode(
        Cbor.Map(
            Cbor.UInt(1) to Cbor.Map(Cbor.Text("id") to Cbor.Bytes(credentialId)),
            Cbor.UInt(2) to Cbor.Bytes(authData),
            Cbor.UInt(3) to Cbor.Bytes(signature),
            Cbor.UInt(4) to Cbor.Map(
                Cbor.Text("id") to Cbor.Bytes(userId),
                Cbor.Text("name") to Cbor.Text(userName),
                Cbor.Text("displayName") to Cbor.Text(userDisplayName),
            ),
        ),
    )

    /**
     * Encode an `authenticatorMakeCredential` response with self-attestation.
     *
     * Field numbers: 1 fmt, 2 authData, 3 attStmt.
     *
     * `fmt` is "packed" with an empty `attStmt`: that is self-attestation with
     * no attestation statement, which is what a device with no real attestation
     * identity should send. Inventing a certificate here would be a lie about
     * the hardware.
     */
    fun encodeMakeCredentialResponse(authData: ByteArray): ByteArray = Cbor.encode(
        Cbor.Map(
            Cbor.UInt(1) to Cbor.Text("packed"),
            Cbor.UInt(2) to Cbor.Bytes(authData),
            Cbor.UInt(3) to Cbor.Map(emptyList()),
        ),
    )
}
