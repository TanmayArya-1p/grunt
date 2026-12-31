package dev.grunt.gruntd

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import java.security.Signature
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
    private val activity: FragmentActivity,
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
     * device, a cancelled prompt, a timeout, or an error. There is no path
     * where an absent prompt is read as consent.
     */
    override fun approve(rpId: String, origin: String): Boolean {
        if (!canAuthenticate()) return false
        approved.set(false)
        return runPrompt(rpId, origin, cryptoObject = null)
    }

    /**
     * Run the prompt bound to a signing operation, then produce the signature.
     *
     * This is the path hardware-backed keys require. The caller supplies an
     * already-armed `Signature` over the bytes to be signed; the prompt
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
        if (!canAuthenticate()) return null
        approved.set(false)

        val produced = AtomicReference<ByteArray?>(null)

        // Arm inside the prompt path: the Keystore operation must be created
        // close to the authentication, and `CryptoObject` binds the prompt to
        // this specific Signature instance.
        val signature = arm()
        val crypto = BiometricPrompt.CryptoObject(signature)

        val ok = runPrompt(rpId, origin, cryptoObject = crypto, onSuccess = { result ->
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
     * @return true if the user approved, false otherwise (including timeout).
     */
    private fun runPrompt(
        rpId: String,
        origin: String,
        cryptoObject: BiometricPrompt.CryptoObject?,
        onSuccess: (BiometricPrompt.AuthenticationResult) -> Unit = {},
    ): Boolean {
        inFlight.lock()
        try {
            val latch = CountDownLatch(1)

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
                            latch.countDown()
                        }

                        override fun onAuthenticationError(code: Int, message: CharSequence) {
                            // Cancellation, lockout, hardware errors. All denial.
                            android.util.Log.i(TAG, "biometric error $code: $message")
                            latch.countDown()
                        }

                        override fun onAuthenticationFailed() {
                            // One bad finger. The prompt stays up for a retry, so
                            // this is not a final answer.
                        }
                    },
                )

                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(titleFor(rpId))
                    .setSubtitle(origin)
                    .setDescription(descriptionFor(rpId))
                    // Device credential is deliberately NOT allowed: a passkey
                    // should need the fingerprint enrolled when the key was
                    // created, not a PIN that may be shoulder-surfed.
                    .setNegativeButtonText("Deny")
                    .setConfirmationRequired(true)
                    .build()

                if (cryptoObject != null) {
                    prompt.authenticate(info, cryptoObject)
                } else {
                    prompt.authenticate(info)
                }
            }

            val answered = try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            return answered && approved.get()
        } finally {
            inFlight.unlock()
        }
    }

    /**
     * True if a prompt could succeed: a strong biometric is enrolled and the
     * device is not locked out.
     */
    fun canAuthenticate(): Boolean {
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
