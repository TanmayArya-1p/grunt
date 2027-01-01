package me.onetincan.grunt

/**
 * The outcome of reading the credential store.
 *
 * ## Why this is not just a `List`
 *
 * The loader used to return `List<StoredCredential>` and swallow every failure
 * into `emptyList()`. That made total key loss render identically to a fresh
 * install: the screen said "No passkeys yet" whether the user had never
 * registered anything, or had thirty credentials whose Keystore key had been
 * invalidated and were now permanently undecryptable.
 *
 * For most apps an empty list is a fine degradation. Here the list *is* the
 * asset. A user who loses their passkeys and is told nothing will not know to
 * re-register until a site refuses them, and by then they may not connect the
 * two events.
 *
 * So the failure gets a type, and the type gets a screen.
 */
sealed interface CredentialsState {

    /** Still reading. */
    data object Loading : CredentialsState

    /** Read successfully. Empty is a real, and different, state. */
    data class Loaded(val credentials: List<StoredCredential>) : CredentialsState

    /**
     * The store exists but could not be decrypted.
     *
     * Almost always a Keystore key that was invalidated, which happens on a
     * device credential change, a factory reset, or certain OEM updates. The
     * ciphertext is still on disk and is now unreadable, so the credentials it
     * holds are gone. This is not recoverable and the UI must say so rather than
     * showing an empty list.
     */
    data class Unreadable(val reason: String) : CredentialsState

    /** The store could not be read at all. Distinct from [Unreadable]: the file
     *  may be fine and something else is wrong, so the advice differs. */
    data class Failed(val reason: String) : CredentialsState

    /** The credentials, or empty for any non-loaded state. */
    val items: List<StoredCredential>
        get() = (this as? Loaded)?.credentials ?: emptyList()
}
