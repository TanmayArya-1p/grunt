package me.onetincan.grunt

import java.security.KeyPair
import java.security.Signature

/**
 * The key operations [Ctap2Core] needs, as an interface.
 *
 * [Ctap2Core] must be unit-testable on a plain JVM, but the Keystore
 * implementation (`StrongBoxKeys`) talks to Android, which only exists on a
 * device. Depending on this interface instead keeps the CTAP2 logic testable
 * without an emulator, and keeps the hardware concern in one place.
 *
 * Implementations must never expose private key material: [prepareSignature]
 * returns a `Signature` object whose key stays in hardware, not the key itself.
 */
interface CredentialKeys {
    /**
     * Generate a signing key for one credential.
     *
     * @param alias keystore alias, unique per credential.
     * @return the alias and the hardware backing actually used.
     */
    fun generateCredentialKey(alias: String): CredentialKey

    /**
     * The P-256 public key for a credential, as a COSE_Key.
     *
     * This exposes **only public material**. The private half never leaves
     * secure hardware, and nothing here returns it; the RP is given this key so
     * it can verify signatures produced by [prepareSignature].
     *
     * A missing key is a failure, never a zero key. An all-zero public key
     * would produce an attestation that a relying party accepts structurally
     * and then fails to verify, which hides a real bug behind a confusing
     * error. Throwing surfaces it at the point of the mistake.
     *
     * @param alias keystore alias of the credential key.
     * @throws NoSecureHardwareException if no key exists under [alias].
     */
    fun publicKey(alias: String): CoseKey

    /**
     * Arm a signature over `data` with the credential key.
     *
     * The caller must then run the biometric prompt and call `Signature.sign()`.
     * Arming and signing are split so the prompt is bound to this specific
     * operation rather than to a general authenticated state.
     *
     * @throws NoSecureHardwareException if the key is missing or was invalidated
     *   by a new biometric enrolment.
     */
    fun prepareSignature(alias: String, data: ByteArray): Signature

    /** True if a key exists under [alias]. */
    fun contains(alias: String): Boolean

    /** Delete one credential key. Idempotent. */
    fun delete(alias: String)

    /** Delete every credential key this app owns. */
    fun deleteAll()
}

/**
 * A generated credential key and where it lives.
 *
 * Plain data, deliberately declared here rather than beside the Keystore
 * implementation, so that this file and [Ctap2Core] stay free of Android
 * imports and can be compiled and tested on a plain JVM.
 */
data class CredentialKey(
    val alias: String,
    val keyPair: KeyPair,
    val backing: KeyBacking,
)

/** Which piece of hardware actually holds a key. */
enum class KeyBacking {
    /** A discrete secure element. Preferred; absent on the target phone. */
    STRONGBOX,

    /** The Trusted Execution Environment. The only option on the target. */
    TEE,
}

/** Thrown when no usable hardware backing exists. Never falls back to software. */
class NoSecureHardwareException(message: String) : Exception(message)

/**
 * Keystore alias prefixes and limits.
 *
 * Here rather than beside the Keystore implementation because [Ctap2Core] needs
 * the prefix to build aliases, and it must compile without Android imports.
 */
object KeyAliases {
    /** Credential aliases are namespaced so `deleteAll` cannot touch others. */
    const val CREDENTIAL_PREFIX = "grunt.cred."

    /** The Keystore key that encrypts the credential file. */
    const val FILE_KEY = "grunt.filekey"

    /** The JCE algorithm for the credential file key. */
    const val FILE_KEY_ALGORITHM = "AES"

    /** Key size for the credential file key. */
    const val FILE_KEY_BITS = 256
}
