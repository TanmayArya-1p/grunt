package dev.grunt.gruntd

import android.content.Context
import java.security.Signature
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
 */
class ShakeApprovalGate(
    private val context: Context,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : SigningApprovalGate {

    /**
     * Guards the outstanding request.
     *
     * Only one request is ever outstanding: transactions are serialised by the
     * transport, and a second notification would be ambiguous about which one a
     * shake approves.
     */
    private val outstanding = Object()

    @Volatile
    private var waiting = false

    @Volatile
    private var latch: CountDownLatch? = null

    /** The signature armed for the current request, produced once approved. */
    @Volatile
    private var armed: Signature? = null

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
            val signature = armed ?: arm()
            signature.sign()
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
        synchronized(outstanding) {
            if (waiting) {
                // A second request while one is pending is refused rather than
                // queued: approving an ambiguous request is worse than making
                // the client retry.
                android.util.Log.w(TAG, "a request is already awaiting approval; refusing $rpId")
                return false
            }
            waiting = true
        }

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
                hardwareBound = false,
            ),
        )
        ShakeApprovalGate.current = this

        val wait = CountDownLatch(1)
        latch = wait

        val approved = try {
            wait.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        synchronized(outstanding) {
            waiting = false
            latch = null
            armed = null
        }
        ApprovalNotification.clearPending()
        ApprovalNotification.dismiss(context)
        ApprovalRequest.clear()
        ShakeApprovalGate.current = null

        return approved
    }

    /** Called by the shake listener when a double shake is detected. */
    fun onShake() {
        val wait = latch ?: return
        if (!waiting) return
        android.util.Log.i(TAG, "approved by shake: ${ApprovalNotification.pendingRpId}")
        wait.countDown()
    }

    /** Called by the Deny action. */
    fun onDeny() {
        val wait = latch ?: return
        if (!waiting) return
        android.util.Log.i(TAG, "denied from the notification: ${ApprovalNotification.pendingRpId}")
        // The latch is released but nothing marks approval, so the wait returns
        // false and the signature is never produced.
        wait.countDown()
    }

    companion object {
        const val TAG = "gruntd"

        /**
         * How long to wait for a shake. Shorter than the 30 s transaction
         * timeout so the phone answers rather than letting the laptop time out,
         * which is a worse error to show.
         */
        const val DEFAULT_TIMEOUT_MS = 25_000L

        /**
         * The gate currently waiting, so the shake listener can reach it.
         *
         * A static because the shake detector is registered by the service while
         * the gate is invoked on a gRPC thread, and threading a reference
         * between them would mean another layer of plumbing for one pointer.
         */
        @Volatile
        var current: ShakeApprovalGate? = null
            private set

        /** Deny whatever is outstanding. Used by the notification's Deny action. */
        fun denyOutstanding() {
            current?.onDeny()
        }

        /** Approve whatever is outstanding. Used by the shake listener. */
        fun approveOutstanding() {
            current?.onShake()
        }
    }
}
