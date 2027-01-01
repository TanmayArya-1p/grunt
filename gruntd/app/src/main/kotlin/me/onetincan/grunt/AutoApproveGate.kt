package me.onetincan.grunt

import java.security.Signature

/**
 * An approval gate that approves everything, for unattended operation.
 *
 * ## This removes R2. That is the point, and it is temporary.
 *
 * `docs/design/PLAN.md` requires an explicit human gesture per assertion, and the whole
 * reason grunt exists rather than a software key on the laptop is that the
 * gesture is structural. This gate deletes that property: any process that can
 * reach the phone on the tailnet can obtain a signature without anyone
 * consenting.
 *
 * It exists because the biometric prompt cannot be tapped when nobody is
 * holding the phone, and the rest of the system is being exercised without
 * that. The settings screen shows this as an active warning rather than a
 * quiet toggle, and [BiometricApprovalGate] is the real implementation.
 *
 * ## What it does not do
 *
 * It does not bypass the Keystore. The credential key is still created with
 * `setUserAuthenticationRequired(true)` and still refuses to sign without an
 * authentication token, so on a device where the key demands per-use auth this
 * gate produces `KEY_USER_NOT_AUTHENTICATED` rather than a signature. That is
 * correct: this gate skips the *prompt*, and nothing here can make hardware
 * forget its own requirement.
 *
 * For unattended use the credential keys must be created with
 * `setUserAuthenticationRequired(false)`, which is a separate, deliberate
 * change to `StrongBoxKeys`.
 */
class AutoApproveGate : SigningApprovalGate {

    /** Every approval is recorded so the UI can show that it happened. */
    @Volatile
    var lastApprovedRpId: String? = null
        private set

    @Volatile
    var approvalCount: Long = 0
        private set

    override fun approve(rpId: String, origin: String): Boolean {
        lastApprovedRpId = rpId
        approvalCount++
        return true
    }

    override fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> Signature,
    ): ByteArray? {
        lastApprovedRpId = rpId
        approvalCount++
        return try {
            arm().sign()
        } catch (e: java.security.SignatureException) {
            // The key still refused. Most likely it was created with per-use
            // authentication, which no gate can bypass. Reported rather than
            // swallowed, because the alternative is a silent failure that looks
            // like a transport problem.
            android.util.Log.e(
                TAG,
                "auto-approve: the keystore refused to sign for $rpId. " +
                    "Credential keys must be created with " +
                    "setUserAuthenticationRequired(false) for unattended use.",
                e,
            )
            null
        } catch (e: RuntimeException) {
            android.util.Log.e(TAG, "auto-approve: arming the signature failed", e)
            null
        }
    }

    companion object {
        const val TAG = "gruntd"
    }
}
