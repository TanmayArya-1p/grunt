package me.onetincan.grunt

import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Credentials persisted to one encrypted file.
 *
 * The whole store is small enough to hold in memory and rewrite on change, so
 * there is no incremental update path: every mutation re-encrypts and rewrites
 * the file. That is simpler and has no partial-write states, at the cost of
 * being O(n) in credentials. For a personal tool with tens of credentials that
 * is the right trade.
 *
 * Reads and writes are guarded by a lock because the gRPC transport is
 * multi-threaded: two concurrent transactions must not interleave a
 * read-modify-write and lose a credential.
 *
 * ## Failure behaviour
 *
 * A file that exists but cannot be decrypted raises [TamperedFileException]
 * rather than being treated as empty. Silently starting over would look
 * identical to "no credentials yet" and would let a single bad read destroy
 * every credential on the next write.
 */
class EncryptedFileCredentialStore(
    private val file: File,
    private val cipher: PayloadCipher,
) : CredentialStore {

    private val lock = ReentrantLock()
    private val atomic = AtomicFileStore(file)

    /** Cached view of the file, loaded on first use. */
    private var cache: MutableList<StoredCredential>? = null

    override fun put(credential: StoredCredential) = lock.withLock {
        val list = load()
        list.removeAll { it.credentialId.contentEquals(credential.credentialId) }
        list.add(credential)
        persist(list)
    }

    override fun find(rpId: String, credentialId: ByteArray?): List<StoredCredential> =
        lock.withLock {
            load().filter { c ->
                c.rpId == rpId &&
                    (credentialId == null || c.credentialId.contentEquals(credentialId))
            }
        }

    override fun all(): List<StoredCredential> = lock.withLock { load().toList() }

    override fun clear() = lock.withLock {
        cache = mutableListOf()
        atomic.delete()
    }

    /** True if a credential file exists on disk. */
    fun exists(): Boolean = lock.withLock { atomic.exists() }

    /**
     * Replace a credential's counter in place.
     *
     * The counter must be persisted *before* the assertion is returned, or a
     * cloned authenticator could reuse a counter value. Failing to write is
     * therefore an error, not something to swallow.
     */
    fun updateSignCount(credentialId: ByteArray, newCount: Long) = lock.withLock {
        val list = load()
        val index = list.indexOfFirst { it.credentialId.contentEquals(credentialId) }
        if (index < 0) {
            throw IllegalStateException("no credential ${credentialId.size} bytes to update")
        }
        list[index] = list[index].copy(signCount = newCount)
        persist(list)
    }

    private fun load(): MutableList<StoredCredential> {
        cache?.let { return it }

        val bytes = atomic.read()
        val loaded = if (bytes == null) {
            // No file yet: a first run, not an error.
            mutableListOf()
        } else {
            val plaintext = cipher.open(bytes)
            CredentialCodec.decode(plaintext).toMutableList()
        }
        cache = loaded
        return loaded
    }

    private fun persist(list: List<StoredCredential>) {
        val plaintext = CredentialCodec.encode(list)
        atomic.write(cipher.seal(plaintext))
        cache = list.toMutableList()
    }
}
