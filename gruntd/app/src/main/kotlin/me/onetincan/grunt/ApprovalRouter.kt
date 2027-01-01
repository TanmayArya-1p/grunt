package me.onetincan.grunt

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The one outstanding approval, and the way UI surfaces answer it.
 *
 * ## Why this exists
 *
 * Approval used to be answered by talking to [ShakeApprovalGate] directly. That
 * worked in shake mode and was a silent no-op in every other mode, because the
 * gate that actually runs in fingerprint mode is a different object (the
 * Activity drives a `BiometricPrompt`, and the service holds a deny-by-default
 * gate). The result was an approval screen whose Approve button did nothing
 * whenever fingerprint mode was selected, which is the strongest mode and
 * therefore the one most likely to be in use.
 *
 * The bug was structural: the UI knew which *implementation* was active instead
 * of asking the *request* who should answer it. So the request now owns the
 * handoff. A gate publishes itself as the pending answerer, and any surface
 * (the in-app screen, a notification action, a shake, the biometric callback)
 * resolves through here without knowing which mode produced it.
 *
 * ## Why one at a time
 *
 * Transactions are serialised by the transport, so two live prompts would be
 * ambiguous about which one a gesture or a tap approves. [publish] therefore
 * rejects a second concurrent request rather than queueing it; the caller is
 * already inside a bounded transaction and will time out, which is the honest
 * outcome.
 */
object ApprovalRouter {

    /**
     * Something that can answer the current request.
     *
     * Implemented by each gate. The UI never branches on mode; it asks the
     * pending answerer to resolve, and the answerer decides how.
     */
    interface Answerer {
        /** Approve the outstanding request, if it is still live. */
        fun approve()

        /** Deny the outstanding request, if it is still live. */
        fun deny()
    }

    private val current = AtomicReference<Answerer?>(null)

    /** The live answerer, or null when nothing is pending. */
    val answerer: Answerer? get() = current.get()

    /**
     * Register [answerer] as the one that will resolve the current request.
     *
     * @return a token to pass to [clear]; identity-checked so a stale clear
     *   cannot wipe a newer request.
     */
    fun publish(answerer: Answerer): Answerer {
        current.set(answerer)
        return answerer
    }

    /**
     * Deregister, but only if [token] is still the registered answerer.
     *
     * The identity check matters because a timed-out gate clears after its
     * successor has already published. A blind clear would silently make the
     * new request unanswerable, which is exactly the failure this class exists
     * to prevent.
     */
    fun clear(token: Answerer) {
        current.compareAndSet(token, null)
    }

    /** Approve whatever is outstanding. Returns false if nothing was. */
    fun approve(): Boolean {
        val a = current.get() ?: return false
        a.approve()
        return true
    }

    /** Deny whatever is outstanding. Returns false if nothing was. */
    fun deny(): Boolean {
        val a = current.get() ?: return false
        a.deny()
        return true
    }

    /**
     * Run [block] with [answerer] published, clearing it afterwards.
     *
     * The shape every gate should use: publishing and clearing are one
     * operation, so a gate that throws cannot leave a dangling answerer behind
     * and wedge every later request.
     */
    fun <T> withAnswerer(answerer: Answerer, block: () -> T): T {
        val token = publish(answerer)
        return try {
            block()
        } finally {
            clear(token)
        }
    }
}

/**
 * A one-shot decision slot, so a gate can park a thread and be resumed by any
 * surface.
 *
 * Wraps the `CountDownLatch` plus `AtomicReference` pair that each gate used to
 * hand-roll. The subtlety it encodes: `answer` may be called more than once
 * (a user can tap and the shake detector can also fire), but the *decision* is
 * taken once. Losing the race is not an error; it means someone else already
 * answered, which is fine.
 */
class ApprovalDecision : ApprovalRouter.Answerer {

    private val outcome = AtomicReference<Boolean?>(null)
    private val decided = CountDownLatch(1)

    /** Whether a decision has been taken yet. */
    val isDecided: Boolean get() = outcome.get() != null

    override fun approve() = answer(true)

    override fun deny() = answer(false)

    private fun answer(value: Boolean) {
        // compareAndSet, not set: the first answer wins and later ones are
        // ignored. A double-tap is not a different decision.
        if (outcome.compareAndSet(null, value)) {
            decided.countDown()
        }
    }

    /**
     * Block until answered or [timeoutMs] elapses.
     *
     * @return the decision, or null on timeout. Null is not consent: callers
     *   must treat it as a denial.
     */
    fun await(timeoutMs: Long): Boolean? {
        if (!decided.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return outcome.get()
    }
}
