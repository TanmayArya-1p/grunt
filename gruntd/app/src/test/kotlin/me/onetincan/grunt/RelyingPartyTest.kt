package me.onetincan.grunt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [RelyingParty] and [RelyingPartyKind].
 *
 * This classification is what stops the approval screen telling a user that a
 * `sudo` prompt is a website. The two look similar on the wire and mean
 * different things, so the rule is pinned rather than left to the composable.
 */
class RelyingPartyTest {

    // ------------------------------------------------------------- pam_u2f

    @Test
    fun `pam_u2f appIds are classified as local logins`() {
        // pamu2fcfg builds exactly this from the hostname. It is the documented
        // convention, not a guess.
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("pam://victos"))
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("pam://laptop"))
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("pam://my-host.example.com"))
    }

    @Test
    fun `a pam appId is not presented as an origin`() {
        val rp = RelyingParty("pam://victos", "")
        assertEquals(RelyingPartyKind.LOCAL, rp.kind)
        // "SIGNING IN TO" would be the lie: nothing is being signed into.
        assertNotEquals("SIGNING IN TO", rp.heading)
        assertEquals("LOGIN ON", rp.heading)
    }

    @Test
    fun `the scheme is stripped for display but the raw id is kept`() {
        val rp = RelyingParty("pam://victos", "")
        assertEquals("victos", rp.display)
        assertEquals("pam://victos", rp.id)
    }

    @Test
    fun `a local login carries an explanation`() {
        // "victos" on its own does not tell the user which machine that is or
        // why the phone is being asked. The gloss is the point.
        val explanation = RelyingParty("pam://victos", "").explanation
        assertTrue("a local login must be explained", explanation != null)
        assertTrue(
            "the explanation must say it is not a website",
            explanation!!.contains("not a website"),
        )
    }

    @Test
    fun `an ssh scheme is also a local login`() {
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("ssh://host"))
    }

    // ------------------------------------------------------------- websites

    @Test
    fun `domains are classified as web`() {
        assertEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("example.com"))
        assertEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("webauthn.test"))
        assertEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("accounts.google.com"))
    }

    @Test
    fun `an https origin is web`() {
        assertEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("https://example.com"))
    }

    @Test
    fun `a website is shown verbatim with no gloss`() {
        val rp = RelyingParty("example.com", "Example")
        assertEquals("example.com", rp.display)
        assertEquals("SIGNING IN TO", rp.heading)
        // A domain is something the user can check themselves; adding a
        // sentence to it would only add noise to the one line that matters.
        assertNull("a web origin needs no explanation", rp.explanation)
    }

    @Test
    fun `a bare single-label host is local, not a website`() {
        // A single-label name is not registrable, so it cannot be a site. It is
        // a machine name.
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("victos"))
    }

    // -------------------------------------------------------------- unknown

    @Test
    fun `an unrecognised identifier is admitted rather than guessed at`() {
        val rp = RelyingParty("urn:something:else", "")
        assertEquals(RelyingPartyKind.UNKNOWN, rp.kind)
        assertEquals("REQUEST FROM", rp.heading)
        // No claim is made about it, and the screen says so.
        assertTrue(rp.explanation!!.contains("does not recognise"))
    }

    @Test
    fun `an unknown identifier is never shown as a website`() {
        // The failure that matters: telling a user a login is a website.
        assertNotEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("urn:example:thing"))
        assertNotEquals(RelyingPartyKind.WEB, RelyingPartyKind.of(""))
    }

    @Test
    fun `an empty identifier does not crash and does not read as a site`() {
        val rp = RelyingParty("", "")
        assertNotEquals(RelyingPartyKind.WEB, rp.kind)
    }

    // ----------------------------------------------------------- case rules

    @Test
    fun `scheme matching is case insensitive`() {
        // Clients are not required to lowercase a scheme, and a mis-cased one
        // must not fall through to "website".
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("PAM://victos"))
        assertEquals(RelyingPartyKind.LOCAL, RelyingPartyKind.of("SSH://host"))
        assertEquals(RelyingPartyKind.WEB, RelyingPartyKind.of("HTTPS://example.com"))
    }

    @Test
    fun `display strips the scheme case insensitively`() {
        assertEquals("victos", RelyingParty("PAM://victos", "").display)
    }

    @Test
    fun `an approval request exposes its classified relying party`() {
        val pending = PendingApproval(
            rpId = "pam://victos",
            origin = "pam://victos",
            receivedAt = 0L,
            timeoutMs = 25_000L,
            hardwareBound = true,
        )
        assertEquals(RelyingPartyKind.LOCAL, pending.relyingParty.kind)
        assertEquals("victos", pending.relyingParty.display)
    }
}
