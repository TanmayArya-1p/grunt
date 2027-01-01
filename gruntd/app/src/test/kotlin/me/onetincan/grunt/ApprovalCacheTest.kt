package me.onetincan.grunt

import org.junit.Test

/**
 * Tests for [ApprovalCache].
 *
 * The cache is the one place that can weaken R2, so the properties that matter
 * are the ones pinned here: expiry is wall-clock and cannot be pushed out, scope
 * is per relying party, and nothing ambient extends it. A bug that made the
 * window slide would be invisible in normal use and would remove the guarantee
 * `PLAN.md` exists to protect.
 */
class ApprovalCacheTest {

    /** A clock the test drives, so no test sleeps. */
    private class FakeClock(var now: Long = 1_000_000) {
        fun advance(ms: Long) { now += ms }
    }

    private fun cache(clock: FakeClock, windowMs: Long = 15 * 60 * 1000L) =
        ApprovalCache(windowMs = windowMs, clock = { clock.now })

    // --------------------------------------------------------------- basics

    @Test
    fun `an unknown relying party is not approved`() {
        assertTrue(!cache(FakeClock()).isApproved("example.com"))
    }

    @Test
    fun `a recorded approval is honoured`() {
        val c = cache(FakeClock())
        c.record("example.com")
        assertTrue(c.isApproved("example.com"))
    }

    @Test
    fun `approval is scoped to the relying party`() {
        // The point of per-RP scope: a passkey for one site grants nothing for
        // another, even for the same user on the same device.
        val c = cache(FakeClock())
        c.record("github.com")
        assertTrue(c.isApproved("github.com"))
        assertTrue(!c.isApproved("gitlab.com"))
    }

    // -------------------------------------------------------------- expiry

    @Test
    fun `approval expires after the window`() {
        val clock = FakeClock()
        val c = cache(clock, windowMs = 60_000)
        c.record("example.com")

        clock.advance(59_999)
        assertTrue(c.isApproved("example.com"), "must still be valid just inside the window")

        clock.advance(2)
        assertTrue(!c.isApproved("example.com"), "must be invalid just outside the window")
    }

    @Test
    fun `re-recording does not extend the window`() {
        // This is the property that makes the cache safe. If a later approval
        // slid the expiry forward, a client issuing requests continuously would
        // hold the window open indefinitely, which is precisely the
        // attacker-controlled expiry the design rejects.
        val clock = FakeClock()
        val c = cache(clock, windowMs = 60_000)
        c.record("example.com")

        repeat(10) {
            clock.advance(5_000)
            c.record("example.com")
        }

        // 50s of the original 60s has elapsed; the window must still close at 60s.
        clock.advance(11_000)
        assertTrue(
            !c.isApproved("example.com"),
            "a burst of approvals must not hold the window open",
        )
    }

    @Test
    fun `an expired entry is purged on read`() {
        val clock = FakeClock()
        val c = cache(clock, windowMs = 1_000)
        c.record("example.com")
        clock.advance(2_000)
        c.isApproved("example.com")
        // After the failed read the entry is gone, so it cannot come back if the
        // clock were to move backwards.
        assertTrue(c.active().isEmpty())
    }

    // ------------------------------------------------------------ invalidation

    @Test
    fun `invalidateAll drops everything`() {
        val c = cache(FakeClock())
        c.record("a.com")
        c.record("b.com")
        c.invalidateAll()
        assertTrue(!c.isApproved("a.com"))
        assertTrue(!c.isApproved("b.com"))
    }

    @Test
    fun `invalidate drops one relying party`() {
        val c = cache(FakeClock())
        c.record("a.com")
        c.record("b.com")
        c.invalidate("a.com")
        assertTrue(!c.isApproved("a.com"))
        assertTrue(c.isApproved("b.com"))
    }

    @Test
    fun `active lists only unexpired entries with time remaining`() {
        val clock = FakeClock()
        val c = cache(clock, windowMs = 60_000)
        c.record("a.com")
        clock.advance(20_000)
        c.record("b.com")

        val active = c.active()
        assertTrue(active.containsKey("a.com"))
        assertTrue(active.containsKey("b.com"))
        // a.com has 40s left, b.com has 60s.
        assertTrue(active["a.com"]!! < active["b.com"]!!)
    }

    // -------------------------------------------------------- caching wrapper

    /** Records how often the underlying gate was consulted. */
    private class CountingGate(private val verdict: Boolean) : SigningApprovalGate {
        var prompts = 0
        override fun approve(rpId: String, origin: String): Boolean {
            prompts++
            return verdict
        }
        override fun approveAndSign(
            rpId: String,
            origin: String,
            arm: () -> java.security.Signature,
        ): ByteArray? {
            prompts++
            return if (verdict) ByteArray(4) else null
        }
    }

    @Test
    fun `the wrapper asks once and then serves from the cache`() {
        val delegate = CountingGate(verdict = true)
        val gate = CachingApprovalGate(delegate, cache(FakeClock()))

        repeat(5) { assertTrue(gate.approve("example.com", "example.com")) }

        assertEquals(1, delegate.prompts, "only the first call should prompt")
    }

    @Test
    fun `a denial is not cached`() {
        // Denying once must not deny forever: the user may change their mind on
        // the next request, and caching a refusal would be a confusing failure.
        val delegate = CountingGate(verdict = false)
        val gate = CachingApprovalGate(delegate, cache(FakeClock()))

        repeat(3) { assertTrue(!gate.approve("example.com", "example.com")) }

        assertEquals(3, delegate.prompts, "every denial must ask again")
    }

    @Test
    fun `the wrapper records cached decisions distinctly`() {
        val delegate = CountingGate(verdict = true)
        val gate = CachingApprovalGate(delegate, cache(FakeClock()))
        val seen = mutableListOf<Triple<String, Boolean, Boolean>>()
        gate.onDecision = { rp, ok, cached -> seen.add(Triple(rp, ok, cached)) }

        gate.approve("example.com", "example.com")
        gate.approve("example.com", "example.com")

        assertEquals(2, seen.size)
        assertTrue(!seen[0].third, "the first decision was not cached")
        assertTrue(seen[1].third, "the second decision came from the cache")
    }

}
