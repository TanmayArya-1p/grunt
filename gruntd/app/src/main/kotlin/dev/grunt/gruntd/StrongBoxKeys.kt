package dev.grunt.gruntd

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey

/**
 * Hardware-backed credential key management, via the Android Keystore.
 *
 * Private keys are generated inside secure hardware and are non-exportable, so
 * "the key never leaves the phone" is structural rather than a promise. Signing
 * requires a fresh user-authentication token, which is what makes each
 * assertion cost one biometric approval.
 *
 * ## StrongBox is a preference, not a requirement
 *
 * The original design required StrongBox (`setIsStrongBoxBacked(true)`). The
 * phone this is being built for — a OnePlus CPH2717 — **has no StrongBox**, only
 * a TEE-backed keystore. Forcing the flag would make the app fail on its only
 * target device.
 *
 * So StrongBox is *attempted* and the TEE is the fallback. Both are
 * hardware-backed and non-exportable; StrongBox additionally resists a
 * compromised TEE. Callers can find out which was used via [KeyBacking], and
 * the choice is reported rather than hidden.
 *
 * This is a deliberate weakening of the original R1 wording. See
 * `docs/design/DECISIONS.md`, "DEVICE REALITY CHECK".
 */
class StrongBoxKeys(
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) },
    /**
     * Whether credential keys demand a biometric per use.
     *
     * True is the design: it is what makes R2 structural. False is for
     * unattended operation, where nobody is present to approve, and it removes
     * R2 entirely. See [AutoApproveGate].
     *
     * This is fixed at key-creation time and cannot be changed afterwards, so
     * flipping it requires deleting and recreating the credentials.
     */
    private val requireUserAuth: Boolean = true,
) : CredentialKeys {

    /**
     * Generate a per-credential EC P-256 signing key.
     *
     * `setIsStrongBoxBacked(true)` is attempted first; if the device has no
     * secure element the key is regenerated on the TEE. The two are separate
     * generation attempts rather than a retry, because the backing is fixed at
     * key-creation time and cannot be changed afterwards.
     *
     * `setInvalidatedByBiometricEnrollment(true)` means enrolling a new
     * fingerprint destroys every existing credential. That is intentional: a
     * passkey that survives an attacker enrolling their own finger is not
     * protecting anything.
     *
     * @param alias keystore alias, unique per credential.
     * @throws NoSecureHardwareException if neither StrongBox nor TEE succeeds.
     */
    override fun generateCredentialKey(alias: String): CredentialKey {
        deleteIfPresent(alias)

        // Prefer StrongBox, fall back to TEE. StrongBoxUnavailableException is
        // the documented signal; the ProviderException path is belt-and-braces
        // because some vendors report it inconsistently.
        return try {
            generateOn(alias, KeyBacking.STRONGBOX, requireUserAuth)
        } catch (e: StrongBoxUnavailableException) {
            generateOn(alias, KeyBacking.TEE, requireUserAuth)
        } catch (e: java.security.ProviderException) {
            generateOn(alias, KeyBacking.TEE, requireUserAuth)
        }
    }

    /**
     * Generate a key and insist on a specific backing.
     *
     * Used by tests and by anyone who wants to require the secure element rather
     * than accept the TEE. Fails rather than silently downgrading.
     */
    fun generateCredentialKey(alias: String, requireStrongBox: Boolean): CredentialKey {
        deleteIfPresent(alias)
        return generateOn(
            alias,
            if (requireStrongBox) KeyBacking.STRONGBOX else KeyBacking.TEE,
            requireUserAuth,
        )
    }

    private fun generateOn(
        alias: String,
        backing: KeyBacking,
        requireUserAuth: Boolean,
    ): CredentialKey {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec(CURVE))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
            .setIsStrongBoxBacked(backing == KeyBacking.STRONGBOX)

        if (requireUserAuth) {
            // Per-use biometric. Without this the key could sign silently,
            // which would remove R2 by construction.
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
        } else {
            // Unattended mode. The key signs whenever the app runs, with no
            // gesture at all. Only correct when nothing is holding the phone;
            // the settings screen says so.
            builder.setUserAuthenticationRequired(false)
        }

        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE,
        )
        generator.initialize(builder.build())
        val pair = generator.generateKeyPair()

        return CredentialKey(alias, pair, backing)
    }

    /**
     * True if a credential key exists under [alias].
     *
     * Note this does not prove the key is usable: a key invalidated by a new
     * biometric enrolment still exists and only fails on use.
     */
    override fun contains(alias: String): Boolean = keyStore.containsAlias(alias)

    /** Delete a credential key. Idempotent. */
    override fun delete(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    /** Forget every credential this app owns. Used by `authenticatorReset`. */
    override fun deleteAll() {
        for (alias in keyStore.aliases()) {
            if (alias.startsWith(ALIAS_PREFIX)) keyStore.deleteEntry(alias)
        }
    }

    /**
     * Initialise a [Signature] over `data` using the credential key.
     *
     * The signature is **not** produced here. With `setUserAuthenticationRequired`
     * the key refuses to sign until the platform has authenticated the user for
     * this operation, so the caller must:
     *
     *  1. call this method to get the `Signature` (its `initSign` arms the
     *     operation and, on API 30+, is what the biometric prompt binds to);
     *  2. show the biometric prompt (see `ApprovalGate`);
     *  3. call `signature.sign()` once the prompt succeeds.
     *
     * Splitting it this way is what ties the prompt to *this* signature rather
     * than to a general "user is authenticated" state.
     *
     * @param alias the credential key.
     * @param data `authenticatorData || clientDataHash`, per CTAP2.
     * @throws NoSecureHardwareException if no key exists under [alias].
     */
    override fun prepareSignature(alias: String, data: ByteArray): Signature {
        val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
            ?: throw NoSecureHardwareException(
                "no credential key for alias '$alias'; it may have been invalidated by a new biometric enrolment",
            )

        return Signature.getInstance(SIGNATURE_ALGORITHM).apply {
            initSign(entry.privateKey)
            update(data)
        }
    }

    /**
     * Read the credential's public key out of the Keystore entry, as a COSE_Key.
     *
     * Only the public half is read. The private key in this entry is
     * non-exportable, and nothing here attempts to obtain it: the JCE gives a
     * public key object and its affine coordinates, which is all the RP needs.
     *
     * P-256 coordinates are field elements of exactly 256 bits, but the JCE
     * returns them as `BigInteger`, which carries no fixed width — a coordinate
     * that happens to start with a zero byte comes back shorter. `CoseKey`
     * left-pads to 32 bytes, which is why this passes the raw `toByteArray()`
     * form rather than padding here.
     *
     * @param alias the credential key.
     * @throws NoSecureHardwareException if no key exists under [alias].
     */
    override fun publicKey(alias: String): CoseKey {
        val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
            ?: throw NoSecureHardwareException(
                "no credential key for alias '$alias'; cannot read a public key for an unknown credential",
            )

        val public = entry.certificate.publicKey as? ECPublicKey
            ?: throw NoSecureHardwareException(
                "credential key for alias '$alias' is not an EC public key; cannot encode it as COSE",
            )

        val point = public.w
        return CoseKey(
            x = point.affineX.toFixedWidth(),
            y = point.affineY.toFixedWidth(),
        )
    }

    /**
     * A `BigInteger` coordinate as big-endian bytes, left-padded to 32.
     *
     * `BigInteger.toByteArray()` is two's-complement and minimal-length: it
     * drops leading zero bytes, and it prepends a `0x00` when the top bit is
     * set, which for a 256-bit coordinate gives 33 bytes. This normalises both
     * cases so `CoseKey` sees at most 32 bytes; it pads the short side itself.
     */
    private fun BigInteger.toFixedWidth(): ByteArray {
        val raw = toByteArray()
        // Strip a leading zero sign byte, which toByteArray() adds for values
        // whose top bit is set. Coordinates are unsigned, so it is not wanted.
        val unsigned = if (raw.size > CoseKey.COORDINATE_BYTES && raw[0] == 0.toByte()) {
            raw.copyOfRange(1, raw.size)
        } else {
            raw
        }

        if (unsigned.size > CoseKey.COORDINATE_BYTES) {
            throw NoSecureHardwareException(
                "EC coordinate is ${unsigned.size} bytes, more than the ${CoseKey.COORDINATE_BYTES} " +
                    "a P-256 key uses; refusing to encode a key that is not P-256",
            )
        }

        return unsigned
    }

    private fun deleteIfPresent(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"

        /** ECDSA over SHA-256, the algorithm CTAP2 expects for ES256. */
        const val SIGNATURE_ALGORITHM = "SHA256withECDSA"

        const val CURVE = "secp256r1"

        /** Credential aliases are namespaced so [deleteAll] cannot touch others. */
        const val ALIAS_PREFIX = "grunt.cred."

        /**
         * The platform feature flag a device sets when it has a discrete secure
         * element. Absent on the target phone (OnePlus CPH2717), present on
         * most Pixel and Samsung flagships.
         */
        const val FEATURE_STRONGBOX = "android.hardware.strongbox_keystore"
    }

    // NOTE — what used to be the "~16 key ceiling" worry.
    //
    // Earlier sessions worried that StrongBox allows only ~16 concurrent keys,
    // and proposed deriving per-credential keys from one StrongBox master key
    // via HKDF. That workaround is NOT needed and should not be built:
    //
    //   * The target phone has no StrongBox, so the ceiling does not apply.
    //   * TEE keystore permits far more keys than a personal tool will ever use.
    //
    // If this is ever run on a StrongBox device and the limit is hit, the
    // failure will be a keystore error at generation time, not silent
    // corruption. Revisit only with evidence from such a device.
}
