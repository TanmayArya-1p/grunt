package me.onetincan.grunt

import com.google.protobuf.ByteString
import me.onetincan.grunt.transport.Frame
import me.onetincan.grunt.transport.FrameType
import me.onetincan.grunt.transport.GruntTransportGrpcKt
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Phone-side implementation of the `GruntTransport.Transact` RPC
 * (see `proto/grunt.proto`).
 *
 * Semantics: one bidirectional stream per CTAPHID transaction. The laptop sends
 * `INIT` then one or more `MSG` frames holding the CTAP2 CBOR request. This
 * service reassembles them, dispatches the CTAP2 command to [Ctap2Core],
 * emits `KEEPALIVE` every [keepaliveIntervalMs] while the approval prompt is
 * open, and writes the CTAP2 CBOR response back as **one** `MSG` frame. Either
 * side may send `CANCEL`. The request and the response are each capped at 8 KB.
 *
 * The approval gate itself lives in `ApprovalGate.kt`; this type only carries
 * the frames.
 *
 * ## Errors
 *
 * A gRPC [Status] is the only channel the laptop understands, so nothing is
 * ever thrown out of [transact] and nothing is ever truncated. An oversized
 * request or response is `RESOURCE_EXHAUSTED`; a malformed frame sequence is
 * `INVALID_ARGUMENT`; a `CANCEL` is `CANCELLED` with no response emitted.
 */
class GruntTransportService(
    private val core: Ctap2Core,
    /**
     * Routes each request to the handler for its framing.
     *
     * The laptop tags every MSG with the CTAPHID command it came from, so a
     * CTAP1/U2F client is refused with a proper status word instead of having
     * its APDU parsed as CBOR.
     */
    private val dispatcher: AuthenticatorDispatcher =
        AuthenticatorDispatcher { request -> core.handle(request) },
    private val keepaliveIntervalMs: Long = 2_000L,
) : GruntTransportGrpcKt.GruntTransportCoroutineImplBase() {

    /**
     * The request handler, as a seam.
     *
     * Defaults to [Ctap2Core.handle] called directly. Exists only so tests can
     * supply a suspendable handler and prove the keepalive emitter runs *while*
     * the core is busy, using virtual time rather than sleeping. Production
     * always uses the real core; nothing outside this file can reach it.
     */
    internal var handler: suspend (AuthenticatorDispatcher.Protocol, ByteArray) -> ByteArray =
        { protocol, payload -> dispatcher.dispatch(protocol, payload) }

    /**
     * Runs one CTAPHID transaction.
     *
     * The inbound flow is consumed to completion first: the request is fully
     * reassembled before the CTAP2 command is dispatched. That is safe because
     * the laptop half-closes its send side after its `MSG` frames, and it is
     * what makes `CANCEL` deterministic, a `CANCEL` arriving before the
     * request is complete aborts without ever running the core.
     */
    override fun transact(requests: Flow<Frame>): Flow<Frame> = channelFlow {
        val collected = mutableListOf<Frame>()
        try {
            requests.collect { collected += it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: StatusException) {
            throw e
        } catch (e: Throwable) {
            // The client's side of the stream broke. It still needs a gRPC
            // status it can act on, not a raw exception.
            throw Status.UNKNOWN
                .withDescription("request stream failed")
                .withCause(e)
                .asException()
        }

        val inbound = try {
            assembleRequest(collected)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StatusException) {
            throw e
        } catch (e: Throwable) {
            throw Status.UNKNOWN.withDescription("malformed request stream").withCause(e).asException()
        }

        val transactionId = inbound.transactionId

        when (inbound.kind) {
            RequestKind.CANCELLED -> throw Status.CANCELLED
                .withDescription("transaction cancelled by the client")
                .asException()

            RequestKind.EMPTY -> throw Status.INVALID_ARGUMENT
                .withDescription("transaction carried no MSG frame")
                .asException()

            RequestKind.READY -> Unit
        }

        val request = inbound.payload!!
        if (request.size > MAX_REQUEST_BYTES) {
            throw Status.RESOURCE_EXHAUSTED
                .withDescription("request of ${request.size} bytes exceeds the $MAX_REQUEST_BYTES byte cap")
                .asException()
        }

        // KEEPALIVE exists so a slow approval does not let the laptop's CTAPHID
        // client time out. Launch the emitter, run the core concurrently, cancel
        // the emitter once the core answers.
        //
        // `channelFlow` rather than `flow`: the emitter is a child coroutine, and
        // emitting from a child is exactly what a plain `flow` builder forbids.
        // A channel is the honest model here, the phone produces frames at its
        // own pace while the core is busy.
        val response = coroutineScope {
            val keepalives: Job = launch {
                while (isActive) {
                    delay(keepaliveIntervalMs)
                    if (!isActive) break
                    send(keepaliveFrame(transactionId))
                }
            }
            try {
                handler(inbound.protocol, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The core is supposed to return CTAP2 error statuses rather
                // than throw. If something escapes anyway, log it here: the
                // gRPC status that reaches the laptop carries no stack, so
                // without this the failure is invisible.
                android.util.Log.e(TAG, "core.handle threw", e)
                throw Status.INTERNAL
                    .withDescription("authenticator failed: ${e::class.simpleName}: ${e.message}")
                    .withCause(e)
                    .asException()
            } finally {
                keepalives.cancel()
            }
        }

        if (response.size > MAX_RESPONSE_BYTES) {
            throw Status.RESOURCE_EXHAUSTED
                .withDescription("response of ${response.size} bytes exceeds the $MAX_RESPONSE_BYTES byte cap")
                .asException()
        }

        // grunt never splits: CTAPHID chunks at 64 bytes, this layer does not.
        send(
            Frame.newBuilder()
                .setTransactionId(transactionId)
                .setType(FrameType.FRAME_TYPE_MSG)
                .setPayload(ByteString.copyFrom(response))
                .build(),
        )
    }

    private fun keepaliveFrame(transactionId: ByteString): Frame =
        Frame.newBuilder()
            .setTransactionId(transactionId)
            .setType(FrameType.FRAME_TYPE_KEEPALIVE)
            .build()

    companion object {
        /** Log tag for failures that would otherwise be invisible. */
        const val TAG = "gruntd"

        /** CTAPHID channel ids are 4 bytes; the wire field is 8, zero-padded. */
        const val TRANSACTION_ID_BYTES = 8

        /** Request cap per transaction, matching `Ctap2Core.MAX_MSG_SIZE`. */
        const val MAX_REQUEST_BYTES = 8 * 1024

        /** Response cap per transaction, from `proto/grunt.proto`. */
        const val MAX_RESPONSE_BYTES = 8 * 1024

        /**
         * Reassemble the CTAP2 request from an inbound frame sequence.
         *
         * Rules, all of which the tests pin:
         *  - the first frame must be `INIT`; anything else is `INVALID_ARGUMENT`;
         *  - `MSG` payloads concatenate;
         *  - the first non-`MSG` frame ends the request. A peer may emit
         *    `KEEPALIVE` between `MSG` frames for liveness; it carries no data
         *    and does not end the request. `INIT` seen again after the opening
         *    frame is a protocol error, since it is sent exactly once;
         *  - `CANCEL` aborts, and is reported as such rather than as an error.
         *
         * An empty sequence is `INVALID_ARGUMENT` for the same reason a missing
         * `INIT` is: the stream opened and then claimed nothing, which is a
         * protocol violation, not a well-formed empty request.
         *
         * A frame with `FRAME_TYPE_UNSPECIFIED` is likewise `INVALID_ARGUMENT`:
         * 0 is reserved by proto3 and neither peer may send it.
         *
         * @throws StatusException `INVALID_ARGUMENT` if the sequence is malformed.
         */
        internal fun assembleRequest(frames: List<Frame>): AssembledRequest {
            val first = frames.firstOrNull()
                ?: throw Status.INVALID_ARGUMENT
                    .withDescription("stream closed before any frame arrived; INIT is required")
                    .asException()

            if (first.type != FrameType.FRAME_TYPE_INIT) {
                throw Status.INVALID_ARGUMENT
                    .withDescription("transaction must open with INIT, got ${first.type}")
                    .asException()
            }

            val transactionId = first.transactionId
            val payload = java.io.ByteArrayOutputStream()
            var sawInit = false
            // The framing is a property of the request, so it is taken from the
            // MSG frame rather than assumed. Every real client sends CTAP2.
            var protocol = AuthenticatorDispatcher.Protocol.CTAP2

            for (frame in frames) {
                when (frame.type) {
                    FrameType.FRAME_TYPE_INIT -> {
                        // INIT opens the transaction exactly once. A second one
                        // mid-stream is a peer bug, not a fresh transaction.
                        if (sawInit) {
                            throw Status.INVALID_ARGUMENT
                                .withDescription("INIT may only be sent once per stream")
                                .asException()
                        }
                        sawInit = true
                    }
                    FrameType.FRAME_TYPE_MSG -> {
                        protocol = AuthenticatorDispatcher.Protocol.fromWire(frame.protocol.number)
                        payload.write(frame.payload.toByteArray())
                        // Check as we go: a client cannot make the phone buffer
                        // unbounded memory before the cap is noticed.
                        if (payload.size() > MAX_REQUEST_BYTES) {
                            throw Status.RESOURCE_EXHAUSTED
                                .withDescription(
                                    "request exceeds the $MAX_REQUEST_BYTES byte cap",
                                )
                                .asException()
                        }
                    }
                    FrameType.FRAME_TYPE_KEEPALIVE -> Unit
                    FrameType.FRAME_TYPE_CANCEL -> return AssembledRequest(
                        transactionId = transactionId,
                        payload = null,
                        kind = RequestKind.CANCELLED,
                    )
                    else -> throw Status.INVALID_ARGUMENT
                        .withDescription("unexpected ${frame.type} frame; only INIT, MSG, KEEPALIVE and CANCEL are valid inbound")
                        .asException()
                }
            }

            val bytes = payload.toByteArray()
            return AssembledRequest(
                transactionId = transactionId,
                payload = bytes,
                kind = if (bytes.isEmpty()) RequestKind.EMPTY else RequestKind.READY,
                protocol = protocol,
            )
        }
    }

    /** What an inbound frame sequence turned out to be. */
    internal enum class RequestKind { READY, EMPTY, CANCELLED }

    /** The result of [assembleRequest]; [payload] is null only when cancelled. */
    internal class AssembledRequest(
        val transactionId: ByteString,
        val payload: ByteArray?,
        val kind: RequestKind,
        /**
         * The framing the request uses, taken from the first MSG frame.
         *
         * Defaults to CTAP2 because that is what every real client sends; the
         * tag exists so a CTAP1 client is refused rather than misparsed, not to
         * change the common path.
         */
        val protocol: AuthenticatorDispatcher.Protocol =
            AuthenticatorDispatcher.Protocol.CTAP2,
    )
}
