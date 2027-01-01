package me.onetincan.grunt

/**
 * Routes an inbound request to the handler for its framing.
 *
 * grunt used to collapse the two CTAPHID command bytes into one opaque blob, so
 * a CTAP1/U2F client had its APDU parsed as CTAP2 and got a confusing error. The
 * laptop now says which framing it is, and this decides what to do about it.
 *
 * ## Why CTAP1 is refused rather than unimplemented
 *
 * Nothing in the current client set sends CTAP1. libfido2 dispatches on the
 * CBOR capability bit in our CTAPHID INIT response, which we set, so `pam_u2f`,
 * OpenSSH and the browsers all use CTAP2. U2F support is not needed and is not
 * built.
 *
 * But "not needed" and "not handled" are different, and the difference is
 * visible to the user. A client that does send a U2F APDU gets
 * [U2F_SW_INS_NOT_SUPPORTED] , the status word U2F defines for exactly this ,
 * rather than two bytes of CTAP2 status that it would misread as something
 * meaningful. An explicit refusal is a better failure than a wrong parse.
 *
 * See `docs/U2F-ARCHITECTURE.md`.
 */
class AuthenticatorDispatcher(
    private val ctap2: Ctap2Handler,
) {

    /**
     * The only thing the dispatcher needs from the CTAP2 core.
     *
     * A narrow interface rather than the concrete class, because `Ctap2Core` is
     * final and constructing a real one needs an approval gate, a key store and
     * a credential store. The dispatcher has no business knowing about any of
     * that; it routes.
     */
    fun interface Ctap2Handler {
        /** Handle one CTAP2 request and return its response. */
        fun handle(request: ByteArray): ByteArray
    }

    /**
     * Handle one request.
     *
     * @param protocol the framing the payload uses, as tagged by the laptop.
     * @param payload the request bytes.
     * @return the response bytes, encoded per the same framing.
     */
    fun dispatch(protocol: Protocol, payload: ByteArray): ByteArray = when (protocol) {
        Protocol.CTAP2 -> ctap2.handle(payload)
        Protocol.CTAP1 -> u2fNotSupported()
        Protocol.UNSPECIFIED -> unspecified()
    }

    /**
     * The U2F status word for an unsupported instruction.
     *
     * `SW_INS_NOT_SUPPORTED`, as two big-endian bytes. U2F responses are a
     * status word rather than a status byte, so this is 0x6D00 and not 0x6D.
     */
    private fun u2fNotSupported(): ByteArray = U2F_SW_INS_NOT_SUPPORTED

    /**
     * A request with no protocol tag.
     *
     * Treated as a protocol error rather than defaulting to CTAP2. A peer that
     * omits the tag is out of contract, and guessing would mean parsing bytes
     * whose framing we do not know.
     */
    private fun unspecified(): ByteArray =
        Cbor.status(Ctap2Core.CtapStatus.INVALID_CBOR.code)

    /** The two wire values, matching the `Protocol` enum in `proto/grunt.proto`. */
    enum class Protocol(val wire: Int) {
        CTAP2(1),
        CTAP1(2),
        UNSPECIFIED(0),
        ;

        companion object {
            /**
             * Decode a wire value.
             *
             * An unknown number is [UNSPECIFIED] rather than an exception: a
             * newer laptop talking to an older phone should get a refusal, not
             * a crash mid-transaction.
             */
            fun fromWire(value: Int): Protocol =
                entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
        }
    }

    companion object {
        /** `SW_INS_NOT_SUPPORTED`, big-endian, as U2F defines it. */
        val U2F_SW_INS_NOT_SUPPORTED = byteArrayOf(0x6d, 0x00)
    }
}
