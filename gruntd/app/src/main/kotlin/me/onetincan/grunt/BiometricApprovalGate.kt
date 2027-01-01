package me.onetincan.grunt

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import java.security.Signature
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The R2 gate, backed by `BiometricPrompt`.
 *
 * This is the component that makes grunt more than a key store: every
 * assertion costs one deliberate biometric approval, showing the relying party
 * the request is actually for.
 *
 * ## Why the prompt is bound to a `CryptoObject`
 *
 * A Keystore key created with `setUserAuthenticationRequired(true)` refuses to
 * sign unless the signature is bound to the authentication. Passing a
 * `CryptoObject` to `BiometricPrompt` is what establishes that binding: the
 * system authorises *this* `Signature`, and the key operation then succeeds.
 *
 * Without it the key fails with `KEY_USER_NOT_AUTHENTICATED`, which is exactly
 * what happened on the first on-device run. A bare boolean approval is not
 * enough for a hardware-backed key, however convincing it looks.
 *
 * ## Why this is blocking
 *
 * [ApprovalGate.approve] runs on the gRPC dispatch thread and must return a
 * boolean, but `BiometricPrompt` is asynchronous and needs a
 * `FragmentActivity` on the main thread. The two are bridged with a latch: the
 * gRPC thread parks while the prompt runs on the main thread.
 *
 * Parking a gRPC thread is acceptable here because a transaction is serialised
 * end to end and bounded by the 30 s transaction timeout, and the prompt itself
 * is given a shorter budget so the phone answers rather than letting the laptop
 * time out.
 */
class BiometricApprovalGate(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : SigningApprovalGate {

    /**
     * Set by the prompt callback, read by the blocked caller.
     *
     * Reset at the start of every [approve] so a previous approval cannot leak
     * into a later one.
     */
    private val approved = AtomicBoolean(false)

    /** Serialises prompts: two simultaneous ones would fight over the sensor. */
    private val inFlight = java.util.concurrent.locks.ReentrantLock()

    /**
     * Ask for one biometric approval.
     *
     * Returns false on every failure path: no enrolled biometric, a locked
     * device, a cancelled prompt, a timeout, no activity to prompt from, or an
     * error. There is no path where an absent prompt is read as consent.
     */
    override fun approve(rpId: String, origin: String): Boolean {
        // No activity means no way to prompt, and no prompt means no consent.
        // The app asks to stay running in the background for exactly this
        // reason; see ActiveActivity.
        val activity = ActiveActivity.current
        if (activity == null) {
            android.util.Log.w(TAG, "no activity to prompt from; denying $rpId")
            return false
        }
        if (!canAuthenticate(activity)) return false
        approved.set(false)
        return runPrompt(activity, rpId, origin, cryptoObject = null)
    }

    /**
     * Run the prompt bound to a signing operation, then produce the signature.
     *
     * This is the path hardware-backed keys require. The caller supplies a
     * function that arms a `Signature` over the bytes to be signed; the prompt
     * authorises it, and the signature is produced in the success callback
     * while the authorisation is live.
     *
     * @return the signature, or null if the user did not approve.
     */
    override fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> Signature,
    ): ByteArray? {
        val activity = ActiveActivity.current
        if (activity == null) {
            android.util.Log.w(TAG, "no activity to prompt from; denying $rpId")
            return null
        }
        if (!canAuthenticate(activity)) return null
        approved.set(false)

        val produced = AtomicReference<ByteArray?>(null)

        // Arm inside the prompt path: the Keystore operation must be created
        // close to the authentication, and `CryptoObject` binds the prompt to
        // this specific Signature instance.
        val signature = arm()
        val crypto = BiometricPrompt.CryptoObject(signature)

        val ok = runPrompt(activity, rpId, origin, cryptoObject = crypto, onSuccess = { result ->
            // `result.cryptoObject` is the authorised Signature. Sign here,
            // inside the callback, while the key is permitted to operate.
            val authorised = result.cryptoObject?.signature
            if (authorised != null) {
                produced.set(
                    try {
                        authorised.sign()
                    } catch (e: Exception) {
                        android.util.Log.e(TAG, "signature failed after approval", e)
                        null
                    },
                )
            }
        })

        return if (ok) produced.get() else null
    }

    /**
     * Show the prompt and block until it is answered.
     *
     * The in-app approval screen is published alongside the system prompt so the
     * user sees the request in the app too, and so the same [PendingApproval]
     * plumbing serves every mode. Tapping Approve there resolves this prompt's
     * decision rather than racing it.
     *
     * @return true if the user approved, false otherwise (including timeout).
     */
    private fun runPrompt(
        activity: FragmentActivity,
        rpId: String,
        origin: String,
        cryptoObject: BiometricPrompt.CryptoObject?,
        onSuccess: (BiometricPrompt.AuthenticationResult) -> Unit = {},
    ): Boolean {
        inFlight.lock()
        try {
            val decision = ApprovalDecision()

            ApprovalNotification.markPending(rpId)
            ApprovalNotification.show(activity, rpId, origin)
            ApprovalRequest.publish(
                PendingApproval(
                    rpId = rpId,
                    origin = origin,
                    receivedAt = System.currentTimeMillis(),
                    timeoutMs = timeoutMs,
                    // The whole point of this mode. The key is gated by the
                    // Keystore, so the screen can say so truthfully.
                    hardwareBound = true,
                ),
            )

            return ApprovalRouter.withAnswerer(decision) {
                activity.runOnUiThread {
                    val prompt = BiometricPrompt(
                        activity,
                        Executors.newSingleThreadExecutor(),
                        object : BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(
                                result: BiometricPrompt.AuthenticationResult,
                            ) {
                                onSuccess(result)
                                approved.set(true)
                                decision.approve()
                            }

                            override fun onAuthenticationError(code: Int, message: CharSequence) {
                                // Cancellation, lockout, hardware errors. All denial.
                                android.util.Log.i(TAG, "biometric error $code: $message")
                                decision.deny()
                            }

                            override fun onAuthenticationFailed() {
                                // One bad finger. The prompt stays up for a
                                // retry, so this is not a final answer.
                            }
                        },
                    )

                    val info = BiometricPrompt.PromptInfo.Builder()
                        .setTitle(titleFor(rpId))
                        .setSubtitle(origin)
                        .setDescription(descriptionFor(rpId))
                        // Device credential is deliberately NOT allowed: a
                        // passkey should need the fingerprint enrolled when the
                        // key was created, not a PIN that may be
                        // shoulder-surfed.
                        .setNegativeButtonText("Deny")
                        .setConfirmationRequired(true)
                        .build()

                    if (cryptoObject != null) {
                        prompt.authenticate(info, cryptoObject)
                    } else {
                        prompt.authenticate(info)
                    }
                }

                val answer = decision.await(timeoutMs)
                answer == true && approved.get()
            }
        } finally {
            ApprovalNotification.clearPending()
            ApprovalNotification.dismiss(activity)
            ApprovalRequest.clear()
            inFlight.unlock()
        }
    }

    /**
     * True if a prompt could succeed: a strong biometric is enrolled and the
     * device is not locked out.
     */
    fun canAuthenticate(activity: FragmentActivity): Boolean {
        val manager = BiometricManager.from(activity)
        return manager.canAuthenticate(ALLOWED_AUTHENTICATORS) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun titleFor(rpId: String): String = "Sign in to $rpId"

    private fun descriptionFor(rpId: String): String =
        "grunt is asking to use your passkey for $rpId."

    companion object {
        const val TAG = "gruntd"

        /**
         * How long to wait for the user. Shorter than the 30 s transaction
         * timeout so the phone can answer "denied" rather than leaving the
         * laptop to time out, which is a worse error to show.
         */
        const val DEFAULT_TIMEOUT_MS = 25_000L

        /**
         * `BIOMETRIC_STRONG` only.
         *
         * Weak biometrics cannot gate a hardware key, and the Keystore requires
         * strong when `setUserAuthenticationRequired(true)` is set on an EC key.
         */
        const val ALLOWED_AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG
    }
}

/**
 * Reports whether this device can gate a key behind biometrics at all.
 *
 * Used at startup to say so plainly, rather than discovering it when the first
 * assertion fails.
 */
object BiometricSupport {
    fun describe(context: android.content.Context): String {
        val manager = BiometricManager.from(context)
        return when (manager.canAuthenticate(BiometricApprovalGate.ALLOWED_AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> "enrolled"
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "no fingerprint enrolled"
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "no biometric hardware"
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "biometric hardware unavailable"
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "security update required"
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> "unsupported"
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN -> "unknown"
            else -> "unavailable"
        }
    }
}
