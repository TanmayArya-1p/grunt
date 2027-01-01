package me.onetincan.grunt

/**
 * The R2 gate: the single point where a human consents to a signature.
 *
 * Every CTAP2 command that can produce a signature or destroy a credential must
 * consult this before releasing key material. It exists as an interface so the
 * policy is impossible to bypass by accident: there is no code path to a
 * signature that does not call [approve].
 *
 * It is deliberately **not** implemented here. The real implementation drives
 * the biometric prompt and the approval UI; tests supply a fake. Keeping it
 * abstract is what lets [Ctap2Core] be tested without a device.
 *
 * ## Why this is blocking, not `suspend`
 *
 * [Ctap2Core.handle] runs on the CTAPHID dispatch path, which is synchronous:
 * one request in, one response out, no coroutine context. A `suspend` gate would
 * force the whole CTAP2 core to be a coroutine, which buys nothing here, the
 * caller has to block for the answer either way.
 *
 * An implementation that needs coroutines (the biometric prompt is one) should
 * bridge internally with `runBlocking`, on a thread it is willing to park.
 *
 * ## What an implementation must guarantee
 *
 * 1. **One prompt per assertion.** Approval is not cached across transactions
 *    beyond the explicit window in `docs/design/PLAN.md` (per-RP, wall-clock, default 15
 *    minutes). It is never extended by presence, location or motion.
 * 2. **The user sees the real relying party.** [rpId] and [origin] come from the
 *    parsed CTAP2 request, not from anything the laptop sends out of band. A
 *    laptop that lies about the origin cannot make the prompt lie.
 * 3. **Failure is denial.** A cancelled prompt, a biometric lockout, an
 *    exception, or an interrupt is `false`. It is never treated as consent.
 * 4. **No silent success.** If the prompt cannot be shown (no enrolled
 *    biometric, screen locked), return `false` rather than signing.
 */
fun interface ApprovalGate {
    /**
     * Ask the user to approve one operation. Blocks until answered.
     *
     * @param rpId the relying party id from the CTAP2 request, shown verbatim.
     * @param origin the origin parsed from the client data, shown so approval is
     *   informed rather than blind.
     * @return `true` only if the user actively approved.
     */
    fun approve(rpId: String, origin: String): Boolean
}

/**
 * An approval gate that can authorise a specific key operation.
 *
 * Hardware-backed keys created with `setUserAuthenticationRequired(true)` do not
 * accept a bare "the user said yes": the platform requires the signature to be
 * bound to the authentication, which on Android means passing a `CryptoObject`
 * to the prompt and signing inside its success callback. A gate that cannot do
 * that produces `KEY_USER_NOT_AUTHENTICATED` from the Keystore even after a
 * perfectly good fingerprint.
 *
 * [Ctap2Core] uses this when the gate implements it, and falls back to
 * [ApprovalGate.approve] otherwise.
 */
interface SigningApprovalGate : ApprovalGate {
    /**
     * Obtain a signature over [data], prompting for approval if needed.
     *
     * Taking the data rather than an armed `Signature` is deliberate: a Keystore
     * operation is single-use, so a wrapper that needs a second attempt (the
     * cache falling back after an aged-out auth token, for instance) must be
     * able to arm a fresh one. Passing an already-armed object would make that
     * impossible and produce an obscure failure.
     *
     * The implementation must run `Signature.sign()` only after the prompt
     * succeeds, while the key is still authorised for the operation.
     *
     * @param arm produces a `Signature` initialised with the credential key and
     *   already fed [data]. Called once per attempt.
     * @return the signature bytes, or null if the user did not approve.
     */
    fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> java.security.Signature,
    ): ByteArray?
}

/**
 * An [ApprovalGate] that always denies.
 *
 * The safe default: if no real gate has been installed, nothing signs. Use this
 * rather than an auto-approving fake anywhere outside a test.
 *
 * Implements [SigningApprovalGate] as well so it can be dropped in wherever the
 * signing form is required, without a wrapper. It denies in both forms, which is
 * the only correct behaviour for a gate with no way to ask.
 */
class DenyAllApprovalGate : SigningApprovalGate {
    override fun approve(rpId: String, origin: String): Boolean = false

    override fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> java.security.Signature,
    ): ByteArray? = null
}
