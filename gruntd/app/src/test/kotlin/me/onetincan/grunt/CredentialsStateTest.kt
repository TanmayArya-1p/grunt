package me.onetincan.grunt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [CredentialsState].
 *
 * The type exists because the loader used to collapse every failure into an
 * empty list, which made total key loss render as a fresh install. These pin the
 * distinction, since it is the difference between telling a user "you have not
 * set this up yet" and "your keys are gone".
 */
class CredentialsStateTest {

    private fun credential(rpId: String) = StoredCredential(
        credentialId = rpId.encodeToByteArray(),
        rpId = rpId,
        userHandle = ByteArray(16),
        keyAlias = "alias-$rpId",
        createdAt = 1L,
    )

    @Test
    fun `loading has no items`() {
        assertEquals(emptyList<StoredCredential>(), CredentialsState.Loading.items)
    }

    @Test
    fun `loaded exposes its items`() {
        val items = listOf(credential("a.test"), credential("b.test"))
        assertEquals(items, CredentialsState.Loaded(items).items)
    }

    @Test
    fun `loaded with nothing is distinct from a failure`() {
        // The whole point of the type. Both produce an empty list to render, and
        // they must not be the same state.
        val empty = CredentialsState.Loaded(emptyList())
        val unreadable = CredentialsState.Unreadable("key gone")

        assertEquals(emptyList<StoredCredential>(), empty.items)
        assertEquals(emptyList<StoredCredential>(), unreadable.items)
        // But they are different values, so the UI can branch.
        assertTrue(
            "an empty store must not equal an unreadable one",
            empty != unreadable,
        )
    }

    @Test
    fun `unreadable is not equal to failed`() {
        // Different advice: an unreadable store means the keys are gone and the
        // user must re-register. A read failure may be transient.
        val a: CredentialsState = CredentialsState.Unreadable("same text")
        val b: CredentialsState = CredentialsState.Failed("same text")
        assertTrue("the two failure kinds must not collapse", a != b)
    }

    @Test
    fun `failures carry their reason`() {
        val reason = "the Keystore key is no longer available"
        assertEquals(reason, CredentialsState.Unreadable(reason).reason)
        assertEquals(reason, CredentialsState.Failed(reason).reason)
    }

    @Test
    fun `items never throws for any state`() {
        // The UI reads `.items` unconditionally, so every variant must answer.
        val states = listOf(
            CredentialsState.Loading,
            CredentialsState.Loaded(emptyList()),
            CredentialsState.Loaded(listOf(credential("x.test"))),
            CredentialsState.Unreadable("r"),
            CredentialsState.Failed("r"),
        )
        states.forEach { it.items }
    }
}
