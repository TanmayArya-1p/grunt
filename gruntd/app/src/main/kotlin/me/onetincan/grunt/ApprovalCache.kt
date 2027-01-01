package me.onetincan.grunt

import java.util.concurrent.ConcurrentHashMap

/**
 * A per-relying-party approval window, so that repeated assertions for the same
 * site do not each cost a fingerprint.
 *
 * ## The rule, and why it is this rule
 *
 * After one biometric approval for a relying party, further assertions for that
 * **same** RP within a fixed wall-clock window skip the prompt. Nothing else
 * extends the window. There is no condition, no signal, no "while the phone is
 * in your pocket" and no increment.
 *
 * That shape is the whole point. An earlier design extended the window on
 * ambient signals, which makes expiry attacker-controlled: if a signal the
 * attacker can supply for free keeps the window open, then an attacker with the
 * laptop gets silent signatures for as long as they keep supplying it. The
 * defect was the *shape* of the rule, not its length, so this cache is
 * deliberately the boring version. See `PLAN.md` "Rejected designs".
 *
 * ## Properties this guarantees
 *
 * - **Wall-clock only.** Expiry is `approvedAt + windowMs`. The clock is
 *   injectable purely so tests can control it; nothing else can move it.
 * - **Per-RP.** An approval for `github.com` grants nothing for `gitlab.com`,
 *   even for the same user on the same device.
 * - **Set once.** The first approval for an RP starts the window. Later
 *   approvals for the same RP *within* the window do **not** extend it, so a
 *   burst of requests cannot hold it open indefinitely.
 * - **Invalidated by a new credential.** `invalidateAll` is called when the
 *   credential set changes, because an approval given before a credential was
 *   created says nothing about the new one.
 *
 * ## What it deliberately does not do
 *
 * It does not cache the *decision* for a specific challenge. Each assertion is
 * still a distinct signature over distinct data; only the human gesture is
 * amortised. Nothing here changes whether an assertion is approved.
 */
class ApprovalCache(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val granted = ConcurrentHashMap<String, Long>()

    /**
     * True if [rpId] has an unexpired approval.
     *
     * Expired entries are dropped on read rather than on a timer, so there is no
     * background thread and no way for a stale entry to survive unnoticed.
     */
    fun isApproved(rpId: String): Boolean {
        val at = granted[rpId] ?: return false
        if (clock() - at >= windowMs) {
            granted.remove(rpId, at)
            return false
        }
        return true
    }

    /**
     * Record an approval for [rpId].
     *
     * If a window is already open for this RP it is **left alone**: re-recording
     * would slide the expiry forward on every request, which is the
     * attacker-controlled expiry this design exists to avoid.
     */
    fun record(rpId: String) {
        granted.putIfAbsent(rpId, clock())
    }

    /**
     * Drop every cached approval.
     *
     * Called when the credential set changes, when the user resets, and
     * whenever the app is brought to the foreground by anything other than an
     * assertion. Cheap to call; being wrong in the "forgot an approval" direction
     * only costs a fingerprint.
     */
    fun invalidateAll() {
        granted.clear()
    }

    /** Drop the approval for one RP. */
    fun invalidate(rpId: String) {
        granted.remove(rpId)
    }

    /**
     * RPs with an unexpired approval, for display.
     *
     * Purges as it goes, so the UI cannot show an entry that has already
     * expired.
     */
    fun active(): Map<String, Long> {
        val now = clock()
        val out = mutableMapOf<String, Long>()
        for ((rp, at) in granted) {
            val remaining = windowMs - (now - at)
            if (remaining > 0) {
                out[rp] = remaining
            } else {
                granted.remove(rp, at)
            }
        }
        return out
    }

    /** The window this cache was built with, for display and tests. */
    fun window(): Long = windowMs

    companion object {
        /**
         * Fifteen minutes, from `PLAN.md`. Long enough that a batch of SSH
         * logins is not a fingerprint each, short enough that an unattended
         * phone is not a standing grant.
         */
        const val DEFAULT_WINDOW_MS = 15 * 60 * 1000L
    }
}

/**
 * Wraps a [SigningApprovalGate] with an [ApprovalCache].
 *
 * Keeps the cache out of the gate implementations so there is exactly one place
 * that decides whether a prompt is needed, and it is testable without Android.
 *
 * The origin is still passed through on a cached approval, so the UI can show
 * what happened even when no prompt appears.
 */
class CachingApprovalGate(
    private val delegate: SigningApprovalGate,
    private val cache: ApprovalCache = ApprovalCache(),
) : SigningApprovalGate {

    /** Called with every approval decision, for logging and the UI. */
    var onDecision: ((rpId: String, approved: Boolean, cached: Boolean) -> Unit)? = null

    override fun approve(rpId: String, origin: String): Boolean {
        if (cache.isApproved(rpId)) {
            onDecision?.invoke(rpId, true, true)
            return true
        }
        val approved = delegate.approve(rpId, origin)
        if (approved) cache.record(rpId)
        onDecision?.invoke(rpId, approved, false)
        return approved
    }

    override fun approveAndSign(
        rpId: String,
        origin: String,
        arm: () -> java.security.Signature,
    ): ByteArray? {
        // A cached approval skips the *gesture*, not the key operation. The key
        // is still used exactly once per assertion, which is what the RP counts;
        // only the fingerprint is amortised.
        //
        // A Keystore operation is single-use, so a fresh Signature is armed here
        // rather than reusing one from the earlier approval, which is already
        // spent.
        if (cache.isApproved(rpId)) {
            onDecision?.invoke(rpId, true, true)
            return try {
                arm().sign()
            } catch (e: java.security.SignatureException) {
                // The auth token has aged out even though the cache window has
                // not (the Keystore's own token lifetime is shorter than 15
                // minutes). Fall through to a fresh prompt rather than failing
                // the assertion.
                android.util.Log.i(LOG_TAG, "cached approval rejected by the keystore; prompting")
                promptAndSign(rpId, origin, arm)
            }
        }
        return promptAndSign(rpId, origin, arm)
    }

    private fun promptAndSign(
        rpId: String,
        origin: String,
        arm: () -> java.security.Signature,
    ): ByteArray? {
        val result = delegate.approveAndSign(rpId, origin, arm)
        if (result != null) cache.record(rpId)
        onDecision?.invoke(rpId, result != null, false)
        return result
    }

    /** Drop every cached approval. */
    fun invalidateAll() = cache.invalidateAll()

    /** The underlying cache, for display. */
    fun cache(): ApprovalCache = cache
}

/** Matches the service's tag so logcat filtering works. */
private const val LOG_TAG = "gruntd"
