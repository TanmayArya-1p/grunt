package me.onetincan.grunt

import java.io.File
import java.io.RandomAccessFile

/**
 * Where credentials live between transactions.
 *
 * An interface so [Ctap2Core] is unit-testable on a plain JVM and so the
 * storage choice stays swappable. The shipping implementation is
 * [EncryptedFileCredentialStore].
 */
interface CredentialStore {
    fun put(credential: StoredCredential)
    fun find(rpId: String, credentialId: ByteArray?): List<StoredCredential>
    fun all(): List<StoredCredential>
    fun clear()
}

/**
 * A credential as persisted on the phone.
 *
 * No private key material appears here. [keyAlias] is a reference to a key in
 * the Keystore, which never leaves hardware.
 *
 * @param credentialId the opaque id the RP will send back.
 * @param rpId the relying party the credential belongs to. A credential is
 *   scoped to exactly one RP, which is why this is part of the lookup.
 * @param userHandle the user id from the RP, needed for discoverable credentials.
 * @param keyAlias Keystore alias of the signing key.
 * @param signCount signature counter, incremented per assertion.
 * @param createdAt wall-clock milliseconds, for ordering and expiry display.
 */
data class StoredCredential(
    val credentialId: ByteArray,
    val rpId: String,
    val userHandle: ByteArray,
    val keyAlias: String,
    val signCount: Long = 0,
    val createdAt: Long = 0,
) {
    // ByteArray has identity equality, so content comparison is needed for
    // credential ids to behave as map keys and in list dedup.
    override fun equals(other: Any?): Boolean =
        other is StoredCredential && credentialId.contentEquals(other.credentialId)

    override fun hashCode(): Int = credentialId.contentHashCode()
}

/**
 * In-memory credential store. **Not persistent**, everything is lost when the
 * process dies.
 *
 * For tests and for bringing the CTAP2 core up. Not for shipping: a passkey that
 * disappears on restart is worse than no passkey.
 */
class InMemoryCredentialStore : CredentialStore {
    private val byRp = LinkedHashMap<String, MutableList<StoredCredential>>()

    override fun put(credential: StoredCredential) {
        val list = byRp.getOrPut(credential.rpId) { mutableListOf() }
        list.removeAll { it.credentialId.contentEquals(credential.credentialId) }
        list.add(credential)
    }

    override fun find(rpId: String, credentialId: ByteArray?): List<StoredCredential> {
        val list = byRp[rpId] ?: return emptyList()
        if (credentialId == null) return list.toList()
        return list.filter { it.credentialId.contentEquals(credentialId) }
    }

    override fun all(): List<StoredCredential> = byRp.values.flatten()

    override fun clear() = byRp.clear()
}

/**
 * Loads and stores the credential file atomically.
 *
 * Split from encryption so the file handling (temp file, fsync, rename) can be
 * tested without a Keystore. [EncryptedFileCredentialStore] supplies the
 * encrypt/decrypt pair; tests supply a fake.
 */
class AtomicFileStore(private val file: File) {

    /** True if the credential file exists. */
    fun exists(): Boolean = file.exists()

    /**
     * Read the file, or null if it does not exist.
     *
     * A read failure other than absence propagates: silently treating an
     * unreadable file as empty would look exactly like "no credentials yet"
     * and could lead to overwriting real data.
     */
    fun read(): ByteArray? {
        if (!file.exists()) return null
        return file.readBytes()
    }

    /**
     * Write the file atomically.
     *
     * The data goes to a sibling temp file, is flushed to disk, and is then
     * renamed over the target. Rename is atomic on the same filesystem, so a
     * crash or a kill mid-write leaves the previous contents intact rather than
     * a half-written file.
     */
    fun write(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")

        RandomAccessFile(tmp, "rw").use { raf ->
            raf.write(bytes)
            // Force the bytes out before the rename, or the rename can land
            // ahead of the data and the file ends up empty after a power loss.
            raf.fd.sync()
        }

        if (!tmp.renameTo(file)) {
            // Some filesystems refuse rename onto an existing file.
            if (!file.delete() || !tmp.renameTo(file)) {
                tmp.delete()
                throw IllegalStateException("could not atomically replace ${file.name}")
            }
        }
    }

    /** Delete the file and any leftover temp file. Idempotent. */
    fun delete() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }
}
