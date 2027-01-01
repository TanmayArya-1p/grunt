package me.onetincan.grunt

import org.junit.Test

/**
 * Tests for [ApprovalMode].
 *
 * The modes look like a UI preference, but they are not: the choice determines
 * whether the credential keys can be hardware-bound, and getting that wrong
 * produced `KEY_USER_NOT_AUTHENTICATED` on the first on-device run. These pin
 * the relationship so it cannot drift.
 */
class ApprovalModeTest {

    @Test
    fun `only biometric mode can bind keys to a user authentication`() {
        assertTrue(
            ApprovalMode.BIOMETRIC.keysCanBeAuthBound,
            "the fingerprint is the only gesture the Keystore can verify",
        )
        assertTrue(!ApprovalMode.SHAKE.keysCanBeAuthBound)
        assertTrue(!ApprovalMode.AUTO.keysCanBeAuthBound)
    }

    @Test
    fun `an unknown or missing name falls back to shake`() {
        // Shake rather than biometric: defaulting to a mode that cannot work
        // without an enrolled fingerprint would leave a fresh install unable to
        // sign, and defaulting to auto would silently remove the gate.
        assertEquals(ApprovalMode.SHAKE, ApprovalMode.fromName(null))
        assertEquals(ApprovalMode.SHAKE, ApprovalMode.fromName(""))
        assertEquals(ApprovalMode.SHAKE, ApprovalMode.fromName("NONSENSE"))
        assertEquals(ApprovalMode.SHAKE, ApprovalMode.fromName("biometric"), "case matters")
    }

    @Test
    fun `every mode round-trips through its name`() {
        for (mode in ApprovalMode.entries) {
            assertEquals(mode, ApprovalMode.fromName(mode.name))
        }
    }

    @Test
    fun `every mode has a label and an explanation`() {
        for (mode in ApprovalMode.entries) {
            assertTrue(mode.label.isNotBlank(), "${mode.name} has no label")
            assertTrue(mode.detail.isNotBlank(), "${mode.name} has no detail")
            // Sentence case, and short enough to sit on one or two lines.
            assertTrue(
                mode.label.first().isUpperCase(),
                "${mode.name}'s label should start uppercase",
            )
        }
    }

    @Test
    fun `the strongest mode is listed first`() {
        // The radio list renders in declaration order, so the order is the
        // recommendation. Biometric first, auto last.
        assertEquals(ApprovalMode.BIOMETRIC, ApprovalMode.entries.first())
        assertEquals(ApprovalMode.AUTO, ApprovalMode.entries.last())
    }

    private fun assertTrue(value: Boolean, message: String = "expected true") {
        if (!value) throw AssertionError(message)
    }

    private fun assertEquals(expected: Any?, actual: Any?, message: String = "") {
        if (expected != actual) {
            throw AssertionError("$message expected <$expected> but was <$actual>")
        }
    }
}
