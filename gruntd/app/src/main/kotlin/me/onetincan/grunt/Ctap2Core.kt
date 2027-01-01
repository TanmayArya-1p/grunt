package me.onetincan.grunt

/**
 * CTAP2 command surface of the phone-side authenticator.
 *
 * A [Ctap2Core] owns the authenticator state: credentials, the approval cache
 * and the hardware-backed keys. It does **not** speak CTAPHID (the laptop does)
 * and does not own the transport (see [GruntTransportService]). It takes one
 * already-reassembled CTAP2 CBOR request and returns one CTAP2 CBOR response,
 * per CTAP 2.1.
 *
 * Every command that can produce a signature goes through [ApprovalGate] first.
 * Nothing here auto-approves.
 *
 * ## Status
 *
 * `getInfo` is implemented. The other three return a CTAP2 "invalid command"
 * error rather than a plausible-looking lie, so a client fails cleanly instead
 * of hanging. See the TODOs for what each needs.
 */
class Ctap2Core(
    private val approvalGate: ApprovalGate,
    private val keys: CredentialKeys,
    private val credentials: CredentialStore = InMemoryCredentialStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * Dispatch one CTAP2 request.
     *
     * The request is a single CBOR blob whose first byte is the command. This
     * never throws for a malformed request: a failure is reported as a CTAP2
     * error response, because the transport has no other way to say "no".
     *
     * @param request CTAP2 CBOR, command byte first.
     * @return CTAP2 CBOR response, status byte first.
     */
    fun handle(request: ByteArray): ByteArray {
        if (request.isEmpty()) return status(CtapStatus.INVALID_LENGTH)

        return try {
            when (request[0].toInt() and 0xff) {
                CMD_MAKE_CREDENTIAL -> makeCredential(request)
                CMD_GET_ASSERTION -> getAssertion(request)
                CMD_GET_INFO -> getInfo()
                CMD_CLIENT_PIN -> status(CtapStatus.UNSUPPORTED_OPTION)
                CMD_RESET -> reset()
                else -> status(CtapStatus.INVALID_COMMAND)
            }
        } catch (e: CtapError) {
            status(e.code)
        } catch (e: Ctap2Messages.ParseException) {
            // A malformed request is the client's fault. It must come back as a
            // CTAP2 error status, never as a thrown exception, or the transport
            // has nothing to send and the client hangs.
            status(e.status)
        } catch (e: Cbor.DecodeException) {
            status(CtapStatus.INVALID_CBOR)
        }
    }

    /**
     * CTAP2 `authenticatorGetInfo` (0x04).
     *
     * Reports only what this authenticator actually enforces. Nothing is
     * advertised optimistically: if `clientPin` were listed here, a browser
     * would try to set a PIN and fail.
     */
    fun getInfo(): ByteArray {
        val response = Cbor.Map(
            Cbor.Text("versions") to Cbor.Arr(listOf(Cbor.Text("FIDO_2_0"))),
            // AAGUID is all-zero: "unset". This is not a vendor identity and
            // must not be invented. If attestation is ever needed, provision a
            // real AAGUID rather than making one up.
            Cbor.Text("aaguid") to Cbor.Bytes(ByteArray(16)),
            Cbor.Text("options") to Cbor.Map(
                // Resident keys are supported; user verification is required
                // per assertion, so `uv` is advertised but `up` alone is not
                // sufficient.
                Cbor.Text("rk") to Cbor.UInt(1),
                Cbor.Text("up") to Cbor.UInt(1),
                Cbor.Text("uv") to Cbor.UInt(1),
                // No PIN: biometrics are the only verification path here, and
                // claiming clientPin without implementing it breaks browsers.
                Cbor.Text("clientPin") to Cbor.UInt(0),
            ),
            Cbor.Text("maxMsgSize") to Cbor.UInt(MAX_MSG_SIZE.toLong()),
        )
        return status(CtapStatus.OK) + Cbor.encode(response)
    }

    /**
     * CTAP2 `authenticatorMakeCredential` (0x01).
     *
     * Parses the request, asks for approval showing the real RP id, generates a
     * credential key, stores the credential, and returns a self-attested
     * response.
     *
     * The approval happens **before** any key is generated, so a denied request
     * leaves no trace on the device.
     */
    fun makeCredential(request: ByteArray): ByteArray {
        val parsed = Ctap2Messages.parseMakeCredential(request.copyOfRange(1, request.size))

        // Refuse a duplicate rather than silently creating a second credential
        // for the same RP and user: the RP sent an excludeList for a reason.
        if (parsed.excludeCredentials.any { excluded ->
                credentials.find(parsed.rpId, excluded).isNotEmpty()
            }
        ) {
            throw CtapError(CtapStatus.INVALID_CREDENTIAL)
        }

        // ES256 is the only algorithm this authenticator can produce. If the RP
        // does not accept it, say so rather than signing with something else.
        if (ALG_ES256 !in parsed.algorithms) {
            throw CtapError(CtapStatus.UNSUPPORTED_ALGORITHM)
        }

        val approved = awaitApproval(parsed.rpId, parsed.rpName)
        if (!approved) throw CtapError(CtapStatus.OPERATION_DENIED)

        val credentialId = randomBytes(CREDENTIAL_ID_BYTES)
        val alias = KeyAliases.CREDENTIAL_PREFIX + credentialId.toHex()

        // The key is created only after approval. If this throws (no secure
        // hardware), nothing has been stored.
        keys.generateCredentialKey(alias)

        // Read the public half back out of the Keystore entry. This happens
        // after generation because there is nothing to read before it, and it
        // is deliberately a separate step: [CredentialKeys] does not hand back
        // a key pair from `generateCredentialKey`, so the only way to get the
        // COSE key is to ask for it by alias.
        val cosePublicKey = keys.publicKey(alias).encode()

        credentials.put(
            StoredCredential(
                credentialId = credentialId,
                rpId = parsed.rpId,
                userHandle = parsed.userId,
                keyAlias = alias,
                signCount = 0,
                createdAt = clock(),
            ),
        )

        val authData = AuthenticatorData.build(
            rpId = parsed.rpId,
            flags = flagsFor(
                userPresent = true,
                userVerified = parsed.userVerification,
                hasAttestedCredentialData = true,
                hasExtensions = false,
            ),
            signCount = 0,
            aaguid = AAGUID,
            credentialId = credentialId,
            cosePublicKey = cosePublicKey,
        )

        return status(CtapStatus.OK) + Ctap2Messages.encodeMakeCredentialResponse(authData)
    }

    /**
     * CTAP2 `authenticatorGetAssertion` (0x02).
     *
     * Resolves the credential, asks for approval showing the real RP id, signs
     * `authenticatorData || clientDataHash`, and returns the assertion.
     */
    fun getAssertion(request: ByteArray): ByteArray {
        val parsed = Ctap2Messages.parseGetAssertion(request.copyOfRange(1, request.size))

        val candidates = resolveCredentials(parsed)
        val credential = candidates.firstOrNull()
            ?: throw CtapError(CtapStatus.NO_CREDENTIALS)

        val approved = awaitApproval(parsed.rpId, parsed.rpId)
        if (!approved) throw CtapError(CtapStatus.OPERATION_DENIED)

        val nextCount = credential.signCount + 1
        val authData = AuthenticatorData.build(
            rpId = parsed.rpId,
            flags = flagsFor(
                userPresent = parsed.userPresence,
                userVerified = parsed.userVerification,
                hasAttestedCredentialData = false,
                hasExtensions = false,
            ),
            signCount = nextCount,
            aaguid = null,
            credentialId = null,
            cosePublicKey = null,
        )

        // Approval and signature are one operation: a hardware key will not sign
        // on a bare "user said yes".
        val signature = awaitApprovalAndSign(
            rpId = parsed.rpId,
            origin = parsed.rpId,
            alias = credential.keyAlias,
            data = authData + parsed.clientDataHash,
        ) ?: throw CtapError(CtapStatus.OPERATION_DENIED)

        // Persist the counter BEFORE returning. A counter that goes backwards
        // between assertions looks like a cloned authenticator to an RP, and
        // failing to write must be an error rather than a silent rewind.
        credentials.put(credential.copy(signCount = nextCount))

        return status(CtapStatus.OK) + Ctap2Messages.encodeGetAssertionResponse(
            credentialId = credential.credentialId,
            authData = authData,
            signature = signature,
            userId = credential.userHandle,
            userName = "",
            userDisplayName = "",
        )
    }

    /**
     * Pick the credentials that could satisfy an assertion request.
     *
     * An `allowList` narrows to exactly those ids. Without one, the RP is
     * asking for a discoverable credential, so every credential for that RP is
     * a candidate.
     */
    private fun resolveCredentials(parsed: Ctap2Messages.GetAssertionRequest): List<StoredCredential> =
        if (parsed.allowCredentials.isEmpty()) {
            credentials.find(parsed.rpId, null)
        } else {
            parsed.allowCredentials.flatMap { id -> credentials.find(parsed.rpId, id) }
        }

    /**
     * CTAP2 `authenticatorReset` (0x07).
     *
     * Wipes every credential. Gated on approval because it is destructive and
     * irreversible.
     */
    fun reset(): ByteArray {
        val approved = awaitApproval(RESET_RP_ID, RESET_RP_ID)
        if (!approved) throw CtapError(CtapStatus.OPERATION_DENIED)

        keys.deleteAll()
        credentials.clear()
        return status(CtapStatus.OK)
    }

    /**
     * Run the approval gate.
     *
     * Any failure , an exception, an interrupt, a broken gate , is a denial.
     * There must be no path where a gate failure is mistaken for consent.
     */
    private fun awaitApproval(rpId: String, origin: String): Boolean {
        return try {
            approvalGate.approve(rpId, origin)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * Run the approval gate and produce a signature over [data].
     *
     * When the gate can bind the prompt to the key operation
     * ([SigningApprovalGate]), that is used: a hardware key created with
     * `setUserAuthenticationRequired(true)` will not sign otherwise, failing
     * with `KEY_USER_NOT_AUTHENTICATED` even after a valid fingerprint.
     *
     * The plain [ApprovalGate.approve] path exists for gates that cannot bind
     * (and for tests), and is only correct for keys that do not require
     * per-use authentication.
     *
     * @return the signature, or null if the user did not approve.
     */
    private fun awaitApprovalAndSign(
        rpId: String,
        origin: String,
        alias: String,
        data: ByteArray,
    ): ByteArray? {
        // Arming is passed as a lambda, not a ready object: a Keystore operation
        // is single-use, so a gate that needs a second attempt (the approval
        // cache falling back after an aged-out auth token) must be able to arm a
        // fresh one.
        val arm: () -> java.security.Signature = {
            try {
                keys.prepareSignature(alias, data)
            } catch (e: NoSecureHardwareException) {
                throw CtapError(CtapStatus.INVALID_CREDENTIAL)
            }
        }

        if (approvalGate is SigningApprovalGate) {
            return try {
                approvalGate.approveAndSign(rpId, origin, arm)
            } catch (e: CtapError) {
                throw e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (e: Throwable) {
                null
            }
        }

        // Fallback: ask for approval, then sign with a fresh operation.
        val approved = try {
            approvalGate.approve(rpId, origin)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Throwable) {
            false
        }
        if (!approved) return null

        return try {
            arm().sign()
        } catch (e: java.security.SignatureException) {
            null
        }
    }

    private fun flagsFor(
        userPresent: Boolean,
        userVerified: Boolean,
        hasAttestedCredentialData: Boolean,
        hasExtensions: Boolean,
    ): Int {
        var f = 0
        if (userPresent) f = f or FLAG_UP
        if (userVerified) f = f or FLAG_UV
        if (hasAttestedCredentialData) f = f or FLAG_AT
        if (hasExtensions) f = f or FLAG_ED
        return f
    }

    private fun randomBytes(n: Int): ByteArray =
        ByteArray(n).also { random.nextBytes(it) }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** A CTAP2 error, carrying the status byte to return. */
    class CtapError(val code: CtapStatus) : Exception(code.name)

    /** CTAP2 status bytes this authenticator can return. */
    enum class CtapStatus(val code: Int) {
        OK(0x00),
        INVALID_COMMAND(0x01),
        INVALID_CBOR(0x02),
        INVALID_LENGTH(0x03),
        INVALID_CREDENTIAL(0x12),
        NO_CREDENTIALS(0x2E),
        USER_ACTION_TIMEOUT(0x2F),
        OPERATION_DENIED(0x27),
        UNSUPPORTED_OPTION(0x2B),
        UNSUPPORTED_ALGORITHM(0x26),
    }

    private fun status(s: CtapStatus): ByteArray = Cbor.status(s.code)

    private val random = java.security.SecureRandom()

    companion object {
        const val CMD_MAKE_CREDENTIAL = 0x01
        const val CMD_GET_ASSERTION = 0x02
        const val CMD_GET_INFO = 0x04
        const val CMD_CLIENT_PIN = 0x06
        const val CMD_RESET = 0x07

        /** Matches the 8 KB transaction cap in `proto/grunt.proto`. */
        const val MAX_MSG_SIZE = 8192

        /** COSE algorithm id for ECDSA with P-256 and SHA-256. */
        const val ALG_ES256 = -7

        /** Credential ids are 32 random bytes; CTAP2 allows up to 1023. */
        const val CREDENTIAL_ID_BYTES = 32

        /**
         * All-zero AAGUID: "unset".
         *
         * Deliberately not a vendor identity. Attestation is self-signed and
         * carries no statement, so claiming an AAGUID would be a lie about the
         * hardware.
         */
        val AAGUID = ByteArray(16)

        /** Shown to the user when reset is requested, in place of an RP id. */
        const val RESET_RP_ID = "(all credentials)"

        // Authenticator data flag bits, CTAP 2.1 §6.1.
        const val FLAG_UP = 0x01
        const val FLAG_UV = 0x04
        const val FLAG_AT = 0x40
        const val FLAG_ED = 0x80
    }
}

/**
 * CTAP2 status bytes mapped from internal errors. Kept here so `Ctap2Core` can
 * throw [CtapError] without knowing about CBOR encoding.
 */
// CredentialStore, StoredCredential and InMemoryCredentialStore live in
// CredentialStore.kt. They were moved out so this file stays free of I/O.

