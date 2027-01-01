package me.onetincan.grunt

import android.content.Context
import java.security.Signature

/**
 * Approval by shaking the phone twice.
 *
 * When a signature is requested this shows a notification naming the relying
 * party and blocks until the user shakes the phone twice, or the request times
 * out. It works from the lock screen, which is the point: a passkey is wanted
 * when the phone is in a pocket, not when it is already in hand and unlocked.
 *
 * ## Why this satisfies R2 rather than defeating it
 *
 * `PLAN.md` requires an explicit gesture per assertion and rejects anything an
 * attacker can supply for free. A double shake is a deliberate physical action
 * that has to happen *after* the request arrives, inside a bounded window, with
 * the phone in hand. It is not a condition that can be left true.
 *
 * The rejected designs were different in kind: pocket detection, geofencing and
 * proximity are all states an attacker can wait out. A shake is an event.
 *
 * ## What it is not
 *
 * It is not a biometric gate. Anyone holding the unlocked phone can shake it,
 * where a fingerprint would need the enrolled finger. That is a real reduction
 * from the biometric design, and it is the reason this is a deliberate choice
 * for a single-user personal tool rather than a default. [BiometricApprovalGate]
 * remains the stronger option.
 *
 * ## How the shake reaches this object
 *
 * Through [ApprovalRouter], not through a static pointer on this class. The
 * pointer approach meant the approval UI had to know which gate implementation
 * was active, and it silently broke in every mode that was not this one. See
 * [ApprovalRouter] for the full account.
 */
class ShakeApprovalGate(
    private val context: Context,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : SigningApprovalGate {

    override fun approve(rpId: String, origin: String): Boolean {
        // Approval without a signing operation, used by `reset`. There is
        // nothing to bind, so the same shake gate applies.
        return awaitShake(rpId, origin)
    }

    override fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> Signature,
    ): ByteArray? {
        if (!awaitShake(rpId, origin)) return null

        // The signature is armed only after approval, and used immediately: a
        // Keystore operation is single-use and must not outlive the decision.
        return try {
            arm().sign()
        } catch (e: java.security.SignatureException) {
            android.util.Log.e(TAG, "signature failed after shake approval", e)
            null
        } catch (e: Throwable) {
            android.util.Log.e(TAG, "could not sign after shake approval", e)
            null
        }
    }

    /**
     * Show the request and wait for a shake.
     *
     * @return true only if the user shook the phone twice before the timeout.
     */
    private fun awaitShake(rpId: String, origin: String): Boolean {
        // Notified on the lock screen, so it is readable and shakeable without
        // unlocking. The in-app screen is published alongside it: the phone's
        // screen is what makes this app worth having, so it shows the request
        // whenever the app is open rather than relying on the notification.
        ApprovalNotification.markPending(rpId)
        ApprovalNotification.show(context, rpId, origin)
        ApprovalRequest.publish(
            PendingApproval(
                rpId = rpId,
                origin = origin,
                receivedAt = System.currentTimeMillis(),
                timeoutMs = timeoutMs,
                // Shake approval cannot bind to the hardware: the Keystore only
                // accepts an auth token from a biometric prompt, so a key that
                // required one could never be used here. See ApprovalMode.
                hardwareBound = false,
            ),
        )

        val decision = ApprovalDecision()
        val result = ApprovalRouter.withAnswerer(decision) {
            val answer = decision.await(timeoutMs)
            if (answer == true) {
                android.util.Log.i(TAG, "approved by shake: $rpId")
            }
            answer == true
        }

        ApprovalNotification.clearPending()
        ApprovalNotification.dismiss(context)
        ApprovalRequest.clear()
        return result
    }

    companion object {
        const val TAG = "gruntd"

        /**
         * How long to wait for a shake. Shorter than the 30 s transaction
         * timeout so the phone answers rather than letting the laptop time out,
         * which is a worse error to show.
         */
        const val DEFAULT_TIMEOUT_MS = 25_000L
    }
}
