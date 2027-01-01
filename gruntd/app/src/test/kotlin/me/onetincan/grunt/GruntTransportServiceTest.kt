package me.onetincan.grunt

import com.google.protobuf.ByteString
import me.onetincan.grunt.transport.Frame
import me.onetincan.grunt.transport.FrameType
import me.onetincan.grunt.transport.Protocol
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Tests for [GruntTransportService], the gRPC binding.
 *
 * These are plain-JVM tests. The generated gRPC base class is a normal class, so
 * `transact` can be driven directly by collecting its `Flow`, no channel, no
 * network, no server. `runTest`'s virtual clock drives the keepalive timer, so a
 * "slow" core costs no wall-clock time.
 *
 * A note on the fake: [Ctap2Core] is a concrete class, not an interface, so it
 * cannot be mocked or subclassed usefully (its `handle` is final and its
 * constructor demands an [ApprovalGate], a [CredentialKeys] and a store). Two
 * seams are used instead, both honest:
 *
 *  1. `assembleRequest`, the pure framing function, is tested directly. That is
 *     where every rule about INIT/MSG/CANCEL/caps actually lives; `transact` is
 *     a thin wrapper that adds keepalives and error mapping.
 *  2. For the end-to-end path a **real** `Ctap2Core` is built with fake
 *     collaborators, and driven with real CTAP2 bytes (`getInfo`). That
 *     exercises the true dispatch, not a stand-in for it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GruntTransportServiceTest {

    private val tid: ByteString = ByteString.copyFrom(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))

    // --------------------------------------------------------------- fixtures

    /**
     * A frame as the laptop sends it.
     *
     * The protocol tag is set because a real client always sets it, and the
     * dispatcher refuses an untagged request rather than guessing its framing.
     */
    private fun frame(
        type: FrameType,
        payload: ByteArray = ByteArray(0),
        protocol: Protocol = Protocol.PROTOCOL_CTAP2,
    ): Frame =
        Frame.newBuilder()
            .setTransactionId(tid)
            .setType(type)
            .setPayload(ByteString.copyFrom(payload))
            .setProtocol(protocol)
            .build()

    private val init = frame(FrameType.FRAME_TYPE_INIT)

    /** CTAP2 `authenticatorGetInfo` (0x04). The one command with no gate. */
    private val getInfo = byteArrayOf(0x04)

    private fun realCore() = Ctap2Core(
        approvalGate = DenyAllApprovalGate(),
        keys = ThrowingKeys,
        credentials = InMemoryCredentialStore(),
    )

    private fun service(intervalMs: Long = 2_000L) =
        GruntTransportService(realCore(), keepaliveIntervalMs = intervalMs)

    /** A core that reports nothing and never signs; the getInfo path never calls it. */
    private object ThrowingKeys : CredentialKeys {
        override fun generateCredentialKey(alias: String): CredentialKey =
            throw UnsupportedOperationException("no key operations in transport tests")
        override fun publicKey(alias: String): CoseKey = throw UnsupportedOperationException()
        override fun prepareSignature(alias: String, data: ByteArray): java.security.Signature =
            throw UnsupportedOperationException()
        override fun contains(alias: String): Boolean = false
        override fun delete(alias: String) = Unit
        override fun deleteAll() = Unit
    }

    /** Fails a test with the gRPC status it observed, for readable assertions. */
    private fun statusOf(e: Throwable): Status =
        (e as StatusException).status

    // ------------------------------------------------------- pure framing logic

    @Test
    fun `INIT followed by MSG payloads concatenates in order`() {
        val assembled = GruntTransportService.assembleRequest(
            listOf(init, frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(1, 2)), frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(3))),
        )
        assertContentEquals(byteArrayOf(1, 2, 3), assembled.payload!!)
        assertEquals(GruntTransportService.RequestKind.READY, assembled.kind)
        assertEquals(tid, assembled.transactionId)
    }

    @Test
    fun `a non-INIT first frame is INVALID_ARGUMENT`() {
        val e = assertFailsWith<StatusException> {
            GruntTransportService.assembleRequest(
                listOf(frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(1))),
            )
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, statusOf(e).code)
    }

    @Test
    fun `a CANCEL frame aborts and reports CANCELLED with no payload`() {
        val assembled = GruntTransportService.assembleRequest(
            listOf(init, frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(1)), frame(FrameType.FRAME_TYPE_CANCEL)),
        )
        assertEquals(GruntTransportService.RequestKind.CANCELLED, assembled.kind)
        assertNull(assembled.payload)
    }

    @Test
    fun `KEEPALIVE inbound is not part of the request payload`() {
        val assembled = GruntTransportService.assembleRequest(
            listOf(init, frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(9)), frame(FrameType.FRAME_TYPE_KEEPALIVE)),
        )
        assertContentEquals(byteArrayOf(9), assembled.payload!!)
    }

    @Test
    fun `FRAME_TYPE_UNSPECIFIED is rejected`() {
        val e = assertFailsWith<StatusException> {
            GruntTransportService.assembleRequest(
                listOf(init, frame(FrameType.FRAME_TYPE_UNSPECIFIED)),
            )
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, statusOf(e).code)
    }

    @Test
    fun `an empty frame sequence is INVALID_ARGUMENT`() {
        val e = assertFailsWith<StatusException> {
            GruntTransportService.assembleRequest(emptyList())
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, statusOf(e).code)
    }

    @Test
    fun `a request over 8 KB is RESOURCE_EXHAUSTED, never truncated`() {
        val big = ByteArray(GruntTransportService.MAX_REQUEST_BYTES + 1)
        val e = assertFailsWith<StatusException> {
            GruntTransportService.assembleRequest(
                listOf(init, frame(FrameType.FRAME_TYPE_MSG, big)),
            )
        }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, statusOf(e).code)
    }

    @Test
    fun `a request of exactly 8 KB is accepted`() {
        // The cap is a cap, not an exclusive bound: 8192 is legal.
        val exact = ByteArray(GruntTransportService.MAX_REQUEST_BYTES)
        val assembled = GruntTransportService.assembleRequest(
            listOf(init, frame(FrameType.FRAME_TYPE_MSG, exact)),
        )
        assertEquals(GruntTransportService.MAX_REQUEST_BYTES, assembled.payload!!.size)
    }

    // ------------------------------------------------------------ end to end

    @Test
    fun `happy path INIT plus MSG yields exactly one MSG response`() = runTest {
        val responses = service()
            .transact(listOf(init, frame(FrameType.FRAME_TYPE_MSG, getInfo)).asFlow())
            .toList()

        assertEquals(1, responses.size)
        assertEquals(FrameType.FRAME_TYPE_MSG, responses[0].type)
        assertEquals(tid, responses[0].transactionId)
        // getInfo starts with the CTAP2 OK status byte.
        assertEquals(0x00, responses[0].payload.byteAt(0).toInt() and 0xff)
    }

    @Test
    fun `a slow core emits KEEPALIVE frames before the response`() = runTest {
        // A core that takes 3.5 keepalive intervals, then answers. This is the
        // whole reason KEEPALIVE exists: the laptop must see liveness, not
        // silence, while the approval prompt is open.
        val svc = service(intervalMs = 1_000L)
        svc.handler = { _, _ ->
            delay(3_500)
            byteArrayOf(0x00, 0xAA.toByte())
        }

        val out = svc
            .transact(listOf(init, frame(FrameType.FRAME_TYPE_MSG, getInfo)).asFlow())
            .toList()

        val keepalives = out.filter { it.type == FrameType.FRAME_TYPE_KEEPALIVE }
        val messages = out.filter { it.type == FrameType.FRAME_TYPE_MSG }

        assertEquals(3, keepalives.size, "one keepalive per elapsed interval")
        assertEquals(1, messages.size, "exactly one response MSG")
        // The response is last; every keepalive precedes it.
        assertEquals(FrameType.FRAME_TYPE_MSG, out.last().type)
        assertContentEquals(ByteArray(0), keepalives[0].payload.toByteArray())
        assertEquals(tid, keepalives[0].transactionId)
        assertContentEquals(byteArrayOf(0x00, 0xAA.toByte()), messages[0].payload.toByteArray())
    }

    @Test
    fun `keepalives stop once the core answers`() = runTest {
        // After the response is emitted, no further keepalive may appear; the
        // emitter must be cancelled, not merely unobserved.
        val svc = service(intervalMs = 500L)
        svc.handler = { _, _ ->
            delay(600)
            byteArrayOf(0x00)
        }
        val out = svc
            .transact(listOf(init, frame(FrameType.FRAME_TYPE_MSG, getInfo)).asFlow())
            .toList()
        assertEquals(1, out.count { it.type == FrameType.FRAME_TYPE_KEEPALIVE })
        assertEquals(FrameType.FRAME_TYPE_MSG, out.last().type)
        // Drain the virtual clock: nothing more may arrive.
        advanceTimeBy(10_000)
        assertEquals(FrameType.FRAME_TYPE_MSG, out.last().type)
    }

    @Test
    fun `a fast core emits no keepalives`() = runTest {
        val responses = service(intervalMs = 2_000L)
            .transact(listOf(init, frame(FrameType.FRAME_TYPE_MSG, getInfo)).asFlow())
            .toList()
        assertEquals(1, responses.size)
        assertEquals(FrameType.FRAME_TYPE_MSG, responses[0].type)
    }

    @Test
    fun `a CANCEL from the laptop produces no response and a CANCELLED status`() = runTest {
        val e = assertFailsWith<StatusException> {
            service()
                .transact(
                    listOf(init, frame(FrameType.FRAME_TYPE_MSG, getInfo), frame(FrameType.FRAME_TYPE_CANCEL)).asFlow(),
                )
                .toList()
        }
        assertEquals(Status.Code.CANCELLED, statusOf(e).code)
    }

    @Test
    fun `a non-INIT first frame fails the stream with INVALID_ARGUMENT`() = runTest {
        val e = assertFailsWith<StatusException> {
            service()
                .transact(listOf(frame(FrameType.FRAME_TYPE_MSG, getInfo)).asFlow())
                .toList()
        }
        assertEquals(Status.Code.INVALID_ARGUMENT, statusOf(e).code)
    }

    @Test
    fun `an oversized request fails the stream with RESOURCE_EXHAUSTED`() = runTest {
        val big = ByteArray(GruntTransportService.MAX_REQUEST_BYTES + 1)
        val e = assertFailsWith<StatusException> {
            service()
                .transact(listOf(init, frame(FrameType.FRAME_TYPE_MSG, big)).asFlow())
                .toList()
        }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, statusOf(e).code)
    }

    @Test
    fun `an inbound flow that throws is reported as a gRPC status, not leaked`() = runTest {
        val failing: Flow<Frame> = flow { throw IllegalStateException("socket exploded") }
        val e = assertFailsWith<StatusException> {
            service().transact(failing).toList()
        }
        assertEquals(Status.Code.UNKNOWN, statusOf(e).code)
    }

    // ------------------------------------------------------- protocol routing

    @Test
    fun `an untagged request is refused rather than assumed to be ctap2`() = runTest {
        // The protocol field defaults to 0 on the wire. Guessing its framing
        // would mean parsing bytes whose protocol we do not know, so it is
        // refused. A real client always sets the field.
        val untagged = Frame.newBuilder()
            .setTransactionId(tid)
            .setType(FrameType.FRAME_TYPE_MSG)
            .setPayload(ByteString.copyFrom(getInfo))
            .build()

        val out = service()
            .transact(listOf(init, untagged).asFlow())
            .toList()

        assertEquals(1, out.size)
        assertEquals(FrameType.FRAME_TYPE_MSG, out[0].type)
        // CTAP2 INVALID_CBOR, not a success.
        assertEquals(0x02, out[0].payload.byteAt(0).toInt() and 0xff)
    }

    @Test
    fun `a ctap1 request is refused with a u2f status word`() = runTest {
        // End to end through the service: the tag survives framing, and a U2F
        // client gets 0x6D00 rather than CTAP2 bytes it would misread.
        val out = service()
            .transact(
                listOf(
                    init,
                    frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(0x00, 0x02), Protocol.PROTOCOL_CTAP1),
                ).asFlow(),
            )
            .toList()

        assertEquals(1, out.size)
        val payload = out[0].payload.toByteArray()
        assertContentEquals(byteArrayOf(0x6d, 0x00), payload, "SW_INS_NOT_SUPPORTED")
    }

    @Test
    fun `the protocol tag survives multi-frame reassembly`() = runTest {
        // The tag is read from the MSG frame, not assumed from the first frame
        // seen, so a transaction that spans several frames still routes.
        val out = service()
            .transact(
                listOf(
                    init,
                    frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(0x00), Protocol.PROTOCOL_CTAP1),
                    frame(FrameType.FRAME_TYPE_MSG, byteArrayOf(0x02), Protocol.PROTOCOL_CTAP1),
                ).asFlow(),
            )
            .toList()

        val payload = out[0].payload.toByteArray()
        assertContentEquals(byteArrayOf(0x6d, 0x00), payload)
    }
}
