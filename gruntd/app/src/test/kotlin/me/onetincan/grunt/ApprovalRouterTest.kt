package me.onetincan.grunt

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for [ApprovalRouter] and [ApprovalDecision].
 *
 * These exist because the app shipped an approval screen whose Approve button
 * did nothing in fingerprint mode. The cause was structural: the UI called
 * `ShakeApprovalGate.approveOutstanding()` directly, so it only worked when the
 * shake gate happened to be the active one. Fingerprint mode installs a
 * different gate, so the button was a silent no-op in the strongest mode.
 *
 * The fix was to make the UI ask the *request* who should answer it. That is
 * what these pin.
 */
class ApprovalRouterTest {

    /** An answerer that records how it was resolved. */
    private class RecordingAnswerer : ApprovalRouter.Answerer {
        val approvals = AtomicInteger(0)
        val denials = AtomicInteger(0)
        override fun approve() { approvals.incrementAndGet() }
        override fun deny() { denials.incrementAndGet() }
    }

    @After
    fun tearDown() {
        // The router is process-wide, so a leaked answerer would make every
        // later test see a phantom pending request.
        ApprovalRouter.answerer?.let { ApprovalRouter.clear(it) }
    }

    // ------------------------------------------------------- routing basics

    @Test
    fun `approve reaches the published answerer`() {
        val a = RecordingAnswerer()
        ApprovalRouter.publish(a)

        assertTrue("approve must report that something was pending", ApprovalRouter.approve())
        assertEquals(1, a.approvals.get())
        assertEquals(0, a.denials.get())
    }

    @Test
    fun `deny reaches the published answerer`() {
        val a = RecordingAnswerer()
        ApprovalRouter.publish(a)

        assertTrue(ApprovalRouter.deny())
        assertEquals(0, a.approvals.get())
        assertEquals(1, a.denials.get())
    }

    @Test
    fun `resolving with nothing pending reports false rather than throwing`() {
        // The UI calls this on a tap, and a tap can race a timeout. Reporting
        // false lets the caller log it; an exception would crash the app on a
        // user's finger.
        assertFalse(ApprovalRouter.approve())
        assertFalse(ApprovalRouter.deny())
    }

    @Test
    fun `the answerer is reachable without knowing which gate published it`() {
        // The whole point. Two different gates, one call site.
        val shakeLike = RecordingAnswerer()
        val biometricLike = RecordingAnswerer()

        ApprovalRouter.publish(shakeLike)
        ApprovalRouter.approve()
        ApprovalRouter.clear(shakeLike)

        ApprovalRouter.publish(biometricLike)
        ApprovalRouter.approve()

        assertEquals(1, shakeLike.approvals.get())
        assertEquals(1, biometricLike.approvals.get())
    }

    // ------------------------------------------------------ stale clearing
    //
    // A timed-out gate clears after its successor has published. A blind clear
    // would make the new request unanswerable, which is the same class of
    // silent failure as the original bug.

    @Test
    fun `clearing a stale answerer does not remove the current one`() {
        val old = RecordingAnswerer()
        val new = RecordingAnswerer()

        ApprovalRouter.publish(old)
        ApprovalRouter.publish(new)
        // The old gate times out and clears itself, late.
        ApprovalRouter.clear(old)

        assertTrue("the newer answerer must survive a stale clear", ApprovalRouter.approve())
        assertEquals(1, new.approvals.get())
        assertEquals(0, old.approvals.get())
    }

    @Test
    fun `clearing the current answerer does remove it`() {
        val a = RecordingAnswerer()
        ApprovalRouter.publish(a)
        ApprovalRouter.clear(a)
        assertFalse(ApprovalRouter.approve())
    }

    @Test
    fun `withAnswerer clears the answerer even when the block throws`() {
        // A gate that throws must not wedge every later request by leaving a
        // dangling answerer behind.
        val a = RecordingAnswerer()
        runCatching {
            ApprovalRouter.withAnswerer(a) { throw IllegalStateException("boom") }
        }
        assertNull("a throwing gate must not leave an answerer published", ApprovalRouter.answerer)
        assertFalse(ApprovalRouter.approve())
    }

    @Test
    fun `withAnswerer returns the block's value`() {
        val a = RecordingAnswerer()
        val result = ApprovalRouter.withAnswerer(a) { "signed" }
        assertEquals("signed", result)
    }

    // --------------------------------------------------------- the decision

    @Test
    fun `a decision starts undecided`() {
        assertFalse(ApprovalDecision().isDecided)
    }

    @Test
    fun `approving a decision resolves it true`() {
        val d = ApprovalDecision()
        d.approve()
        assertTrue(d.isDecided)
        assertEquals(true, d.await(0))
    }

    @Test
    fun `denying a decision resolves it false`() {
        val d = ApprovalDecision()
        d.deny()
        assertTrue(d.isDecided)
        assertEquals(false, d.await(0))
    }

    @Test
    fun `approving and denying the same decision keeps the first answer`() {
        // The user can tap Approve while the shake detector also fires. A
        // double answer is not a different decision, and it must not flip.
        val d = ApprovalDecision()
        d.approve()
        d.deny()
        assertEquals(true, d.await(0))

        val e = ApprovalDecision()
        e.deny()
        e.approve()
        assertEquals(false, e.await(0))
    }

    @Test
    fun `an unanswered decision times out to null, which is not consent`() {
        // Null rather than false, so a caller cannot accidentally treat "nobody
        // answered" as "the user said no" without looking. Both deny, but the
        // distinction is visible at the call site.
        val d = ApprovalDecision()
        assertNull(d.await(20))
        assertFalse(d.isDecided)
    }

    @Test
    fun `awaiting a decision releases when another thread answers`() {
        // The real shape: a gRPC thread parks, the UI thread answers. If this
        // does not work, the transaction times out with the prompt still up.
        val d = ApprovalDecision()
        val parked = CountDownLatch(1)
        var answer: Boolean? = null

        val waiter = Thread {
            answer = d.await(5_000)
            parked.countDown()
        }
        waiter.start()

        Thread.sleep(50)
        d.approve()
        assertTrue("the waiter must wake", parked.await(3, TimeUnit.SECONDS))
        assertEquals(true, answer)
    }

    @Test
    fun `a decision can be the published answerer and resolves through the router`() {
        // End to end: what the in-app Approve button actually does.
        val d = ApprovalDecision()
        ApprovalRouter.withAnswerer(d) {
            ApprovalRouter.approve()
            assertEquals(true, d.await(0))
        }
    }
}
