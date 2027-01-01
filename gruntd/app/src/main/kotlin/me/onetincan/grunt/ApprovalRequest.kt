package me.onetincan.grunt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The request currently waiting for approval, as the UI needs to show it.
 *
 * This is the app's headline surface. The notification alone is not enough: any
 * other app can draw over a notification, it collapses, and it shows the
 * relying party in one truncated line. The whole reason to hold keys on a phone
 * rather than a laptop is that the phone has a screen the laptop cannot draw on,
 * so there has to be a screen.
 */
data class PendingApproval(
    /** The relying party id, from the parsed CTAP2 request. */
    val rpId: String,
    /** The origin from the client data, shown verbatim. */
    val origin: String,
    /** When the request arrived, for the countdown. */
    val receivedAt: Long,
    /** How long the caller will wait, milliseconds. */
    val timeoutMs: Long,
    /**
     * Whether the credential key is bound to the phone's secure hardware.
     *
     * Shown because it is the difference between "the hardware will refuse a
     * signature you did not make" and "this app is deciding". A user choosing
     * between modes deserves to see which one is active at the moment it
     * matters.
     */
    val hardwareBound: Boolean,
) {
    /**
     * The relying party, classified.
     *
     * `pam_u2f` sends `pam://$HOSTNAME`, which is not an origin and must not be
     * presented as one. Classifying here rather than in the composable keeps the
     * rule testable. See [RelyingParty].
     */
    val relyingParty: RelyingParty get() = RelyingParty(id = rpId, name = "")
}

/**
 * The single outstanding approval request.
 *
 * A process-wide singleton because it is read by the Compose tree and written by
 * the approval gate, which runs on a gRPC thread. There is only ever one
 * request: transactions are serialised by the transport, and two simultaneous
 * prompts would be ambiguous about which one a gesture approves.
 */
object ApprovalRequest {
    private val _pending = MutableStateFlow<PendingApproval?>(null)
    val pending: StateFlow<PendingApproval?> = _pending.asStateFlow()

    /** The current value, for non-composable readers. */
    val current: PendingApproval? get() = _pending.value

    fun publish(request: PendingApproval) {
        _pending.value = request
    }

    fun clear() {
        _pending.value = null
    }
}
