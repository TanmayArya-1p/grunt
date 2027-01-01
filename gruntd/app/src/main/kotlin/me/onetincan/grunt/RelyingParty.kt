package me.onetincan.grunt

/**
 * What the relying party identifier actually is, and how to describe it.
 *
 * A CTAP2 request carries an rpId. For a website that is a domain, and calling
 * it an origin is accurate. For `pam_u2f` it is `pam://$HOSTNAME`, which is a
 * local convention, not a name any browser or CA could vouch for. Presenting the
 * two identically on the approval screen would be a lie of framing: the user is
 * being asked to trust a string, and the string's provenance is part of what
 * they are trusting.
 *
 * The mismatch is worst in the direction you would not expect. A domain is
 * something the user can recognise and check against the address bar. `pam://`
 * is opaque to anyone who did not configure it, and it is the *laptop* that
 * chose it, not an identity provider. So the screen says so.
 *
 * AAGUID is all-zero for the same kind of reason: claiming a vendor identity we
 * cannot back. This keeps the same honesty at the point of decision.
 *
 * See `docs/U2F-ARCHITECTURE.md`.
 */
enum class RelyingPartyKind {
    /** A website: `example.com`. The common case, and the only one with a browser behind it. */
    WEB,

    /**
     * A local login, from `pam_u2f` or similar.
     *
     * `pam://hostname` or a bare hostname. No certificate, no registry, nothing
     * to check the name against: it identifies the machine that asked.
     */
    LOCAL,

    /**
     * Something we do not recognise.
     *
     * Shown verbatim with no claim attached. Refusing outright would break a
     * legitimate client we have not seen; inventing a category would be worse
     * than admitting we do not know.
     */
    UNKNOWN,
    ;

    companion object {
        /**
         * Classify an rpId.
         *
         * Deliberately a small, explicit rule rather than anything clever. The
         * cost of misclassifying a domain as local is a slightly wrong label;
         * the cost of misclassifying a local id as a domain is telling the user
         * a login is a website, which is the thing this exists to prevent.
         */
        fun of(rpId: String): RelyingPartyKind {
            // `pam_u2f` writes exactly this. It is the documented convention,
            // not a guess: pamu2fcfg builds it from the hostname.
            if (rpId.startsWith("pam://", ignoreCase = true)) return LOCAL

            // Other local-login schemes seen in the wild from similar tooling.
            if (rpId.startsWith("ssh://", ignoreCase = true)) return LOCAL

            // A bare hostname with no scheme and no dot is a local name: a
            // single-label domain is not registrable. `victos` is local;
            // `example.com` is not.
            if (!rpId.contains(':') && !rpId.contains('.') && rpId.isNotBlank()) return LOCAL

            // A dot and no scheme is a domain, which is what a website sends.
            if (!rpId.contains(':') && rpId.contains('.')) return WEB

            // https://... is unambiguously a web origin.
            if (rpId.startsWith("https://", ignoreCase = true)) return WEB

            return UNKNOWN
        }
    }
}

/**
 * A relying party identifier, classified, with the label the approval screen
 * should use.
 *
 * Kept as a value rather than a set of helpers on the screen so the classification
 * is unit-testable, which matters: it is the difference between telling the user
 * "this is a website" and "this is a login on a machine you configured".
 */
data class RelyingParty(
    /** The raw identifier, exactly as the request carried it. */
    val id: String,
    /** A human-readable name from the request, if the client sent one. */
    val name: String,
) {
    /** How to describe [id] to a person. */
    val kind: RelyingPartyKind = RelyingPartyKind.of(id)

    /**
     * The heading above the identifier.
     *
     * "SIGNING FOR" reads as an origin, which is wrong for a local login. The
     * heading is the user's only cue about what they are looking at, so it
     * changes with the kind.
     */
    val heading: String
        get() = when (kind) {
            RelyingPartyKind.WEB -> "SIGNING IN TO"
            RelyingPartyKind.LOCAL -> "LOGIN ON"
            RelyingPartyKind.UNKNOWN -> "REQUEST FROM"
        }

    /**
     * The identifier with scheme noise stripped for display.
     *
     * `pam://victos` shows as `victos`. The banner above already says this is a
     * local login, so the scheme adds nothing a reader can use and pushes the
     * part they can recognise toward the wrap.
     */
    val display: String
        get() = when (kind) {
            RelyingPartyKind.LOCAL -> id.substringAfter("://", id)
            else -> id
        }

    /**
     * A one-line explanation, or null when the identifier speaks for itself.
     *
     * A domain needs no gloss. A local login does: "victos" alone does not tell
     * the user which machine that is, or why the phone is being asked.
     */
    val explanation: String?
        get() = when (kind) {
            RelyingPartyKind.WEB -> null
            RelyingPartyKind.LOCAL ->
                "A login on your computer, not a website. The name is whatever " +
                    "that machine calls itself, so it is only as trustworthy as " +
                    "the machine itself."
            RelyingPartyKind.UNKNOWN ->
                "grunt does not recognise this identifier, so it makes no claim " +
                    "about what it is. Approve only if you started this."
        }
}
