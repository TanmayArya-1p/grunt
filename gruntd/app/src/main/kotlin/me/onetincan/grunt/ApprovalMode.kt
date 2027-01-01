package me.onetincan.grunt

/**
 * How a signature gets approved.
 *
 * The three modes are not interchangeable conveniences: they differ in *who
 * enforces the gesture*, and that determines whether the credential keys can be
 * hardware-bound at all. Getting this wrong produced
 * `KEY_USER_NOT_AUTHENTICATED` on the first on-device run, so the relationship is
 * spelled out here rather than left implicit in the service.
 *
 * | Mode | Gesture | Enforced by | Keys auth-bound | Works locked |
 * | --- | --- | --- | --- | --- |
 * | [BIOMETRIC] | fingerprint | the Keystore | yes | no |
 * | [SHAKE] | double shake | this app | no | yes |
 * | [AUTO] | none | nothing | no | yes |
 *
 * ## Why the modes cannot be mixed
 *
 * A key created with `setUserAuthenticationRequired(true)` refuses to sign
 * without a Keystore auth token, and only `BiometricPrompt` can produce one.
 * So [BIOMETRIC] is the only mode that can use hardware-bound keys, and it is
 * the only one the OS actually verifies: in the other two, the app decides
 * whether a gesture happened and nothing below it can tell the difference.
 *
 * That is the honest trade. [BIOMETRIC] is what `PLAN.md` describes and is the
 * strongest. [SHAKE] exists because a passkey wanted while the phone is in a
 * pocket cannot be approved by a fingerprint without taking it out and
 * unlocking, which would make this slower than the YubiKey R4 compares against.
 * [AUTO] removes the gesture entirely and is for unattended use only.
 */
enum class ApprovalMode(
    /** What the settings screen calls it. */
    val label: String,
    /** One line on what it means, shown under the choice. */
    val detail: String,
) {
    /**
     * Fingerprint per assertion, keys in hardware.
     *
     * The strongest option: the platform verifies the gesture, and the key
     * cannot be used without it even if this app is compromised.
     */
    BIOMETRIC(
        label = "Fingerprint",
        detail = "Each signature asks for your fingerprint. The strongest, and " +
            "the key cannot be used without it.",
    ),

    /**
     * Double shake, works from the lock screen.
     *
     * A deliberate physical gesture, but one this app checks rather than the
     * platform, so the keys are not hardware-bound and anyone holding the phone
     * can approve.
     */
    SHAKE(
        label = "Shake twice",
        detail = "A notification names the site; shake the phone twice to sign. " +
            "Works from the lock screen. Anyone holding the phone can approve.",
    ),

    /**
     * No gesture at all.
     *
     * Unattended only. Any process that can reach the phone on the tailnet can
     * obtain a signature.
     */
    AUTO(
        label = "None",
        detail = "Signatures are granted without asking. Any process on your " +
            "tailnet can obtain one.",
    ),

    ;

    /** True when the keys can be hardware-bound to a user authentication. */
    val keysCanBeAuthBound: Boolean get() = this == BIOMETRIC

    companion object {
        fun fromName(name: String?): ApprovalMode =
            entries.firstOrNull { it.name == name } ?: SHAKE
    }
}
