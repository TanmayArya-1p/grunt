package me.onetincan.grunt

import io.grpc.Context
import io.grpc.Contexts
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

/**
 * Records every inbound RPC, so the phone can show that the laptop actually
 * reached it.
 *
 * This exists because the phone is the **server**: the laptop dials the phone,
 * not the other way round. A check that dials out from the phone tests nothing,
 * since nothing on the laptop listens. What proves the path is an inbound
 * connection arriving, which is what this observes.
 */
class InboundObserver(
    private val onCall: (InboundCall) -> Unit,
) : ServerInterceptor {

    /**
     * One inbound connection.
     *
     * @param at epoch millis, when the call arrived.
     * @param method the gRPC method, e.g. `grunt.transport.v1.GruntTransport/Transact`.
     * @param peer the caller's address, as gRPC reports it.
     */
    data class InboundCall(
        val at: Long,
        val method: String,
        val peer: String,
    )

    private val count = AtomicLong(0)

    /** How many calls have arrived since the server started. */
    fun count(): Long = count.get()

    override fun <ReqT, RespT> interceptCall(
        call: ServerCall<ReqT, RespT>,
        headers: Metadata,
        next: ServerCallHandler<ReqT, RespT>,
    ): ServerCall.Listener<ReqT> {
        count.incrementAndGet()

        val peer = runCatching {
            val remote = call.attributes.get(io.grpc.Grpc.TRANSPORT_ATTR_REMOTE_ADDR)
            when (remote) {
                is InetSocketAddress -> "${remote.address?.hostAddress ?: remote.hostString}:${remote.port}"
                null -> "unknown"
                else -> remote.toString()
            }
        }.getOrDefault("unknown")

        onCall(InboundCall(at = System.currentTimeMillis(), method = call.methodDescriptor.fullMethodName, peer = peer))

        return Contexts.interceptCall(Context.current(), call, headers, next)
    }
}
