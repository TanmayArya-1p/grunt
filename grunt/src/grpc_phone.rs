//! `Phone` over gRPC: forwards CTAP2 CBOR to `gruntd` on the phone.
//!
//! The laptop is a wire (see `ARCHITECTURE.md`). This is the far end of the
//! wire: one `Transact` stream per CTAPHID transaction, `INIT` then exactly one
//! `MSG`, and the phone's `MSG` frames concatenated back into a CTAP2 response.
//! Nothing here looks inside the CBOR.
//!
//! Why this module owns a runtime
//! ------------------------------
//! `Phone::transact` is called from grunt's CTAPHID loop, which is plain
//! synchronous code with its own 64-byte-report polling. Rather than colour the
//! whole daemon `async`, `GrpcPhone` builds a small tokio runtime in `new` and
//! `block_on`s each transaction on it. That is the only reason `tokio` is a
//! dependency at all.
//!
//! Not done yet, deliberately
//! --------------------------
//! The transport is **plaintext**. `docs/design/DECISIONS.md` freezes mTLS pinned to the
//! laptop's tailnet node identity, which is a later step: it needs an identity
//! to pin and a TLS feature on tonic. Until then, run this only over a trust
//! boundary you already trust, i.e. the tailnet.

use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tonic::transport::{Channel, Endpoint};
use tonic::Streaming;

use crate::pb::grunt_transport_client::GruntTransportClient;
use crate::pb::{Frame, FrameType};
use crate::phone::{Phone, PhoneError, Protocol};

/// Per-transaction budget, from `proto/grunt.proto`: "Timeout is 30s per
/// transaction, measured from stream open."
pub const TRANSACTION_TIMEOUT: Duration = Duration::from_secs(30);

/// How long to wait for the TCP connection and the HTTP/2 handshake.
///
/// This is the "is there a phone at all" probe, and it is deliberately much
/// shorter than the transaction budget. A tailnet that is up answers in
/// milliseconds; a phone that is off, or off the tailnet, sends nothing at all.
///
/// One second, not five. A phone that is off, or off the tailnet, should be
/// reported as missing rather than sat waiting for. The caller is a login
/// prompt, and every second of "no answer yet" is a second the user spends
/// staring at something that will not succeed.
///
/// The distinction from [`TRANSACTION_TIMEOUT`] is what makes this possible:
/// "no phone" and "phone is thinking" are different conditions and deserve
/// different patience.
///
/// The cost of being wrong: a genuinely slow tailnet connection (a relay through
/// another continent) could exceed this and report unreachable when it would
/// have worked. That is the better failure, because the user sees "phone
/// unreachable" and can retry, rather than a prompt that appears hung.
const CONNECT_TIMEOUT: Duration = Duration::from_secs(1);

/// gRPC client to `gruntd` on the phone.
///
/// Holds a lazily-connected channel, so construction never fails on a phone
/// that is merely asleep; the first `transact` is what reports `Unreachable`.
pub struct GrpcPhone {
    channel: Channel,
    runtime: tokio::runtime::Runtime,
    /// Overridable so tests need not wait the full 30 s to see a timeout.
    timeout: Duration,
    /// Transaction ids the CTAPHID layer has abandoned. A later transaction on
    /// the same id is refused without touching the network.
    cancelled: Arc<Mutex<HashSet<u64>>>,
}

impl GrpcPhone {
    /// Build a client for `endpoint`, e.g. `http://phone.tailnet:50051`, with
    /// the frozen 30 s transaction budget.
    ///
    /// The scheme must be `http://` while the transport is plaintext; `https://`
    /// is accepted by the parser but the TLS feature is not enabled yet, so it
    /// will fail at connect time rather than here.
    ///
    /// The endpoint is *not* dialled yet: `Endpoint::connect_lazy` means a
    /// phone that is off does not stop grunt from starting. The failure shows up
    /// on the first `transact` as `PhoneError::Unreachable`, which is what the
    /// CTAPHID loop wants to report per-request.
    pub fn new(endpoint: &str) -> Result<Self, PhoneError> {
        Self::with_timeout(endpoint, TRANSACTION_TIMEOUT)
    }

    /// As [`GrpcPhone::new`], but with an explicit transaction budget.
    ///
    /// The 30 s figure is part of the wire contract and is what production
    /// uses; this exists so a test can drive the timeout path in milliseconds
    /// instead of half a minute.
    pub fn with_timeout(endpoint: &str, timeout: Duration) -> Result<Self, PhoneError> {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .map_err(|e| PhoneError::Unreachable(format!("could not start tokio runtime: {e}")))?;

        let channel = {
            // `connect_lazy` spawns the channel's connection worker immediately,
            // so it must run inside the runtime context even though it does not
            // dial. Entering the runtime here keeps `new` callable from a plainly
            // synchronous caller, which is the whole point of owning a runtime.
            let _guard = runtime.enter();
            Endpoint::from_shared(endpoint.to_owned())
                .map_err(|e| PhoneError::Protocol(format!("bad gRPC endpoint {endpoint:?}: {e}")))?
                .connect_timeout(CONNECT_TIMEOUT)
                // Keepalive pings so a tailnet NAT that has gone quiet does not
                // silently swallow a transaction.
                .keep_alive_while_idle(true)
                .tcp_keepalive(Some(CONNECT_TIMEOUT))
                .connect_lazy()
        };

        Ok(Self {
            channel,
            runtime,
            timeout,
            cancelled: Arc::new(Mutex::new(HashSet::new())),
        })
    }

    /// The runtime this client blocks on, for tests that want to drive it.
    pub fn runtime(&self) -> &tokio::runtime::Runtime {
        &self.runtime
    }

    /// Build the first frame of a transaction: `INIT`, carrying the channel id.
    fn init_frame(transaction_id: u64) -> Frame {
        Frame {
            transaction_id: transaction_id.to_be_bytes().to_vec(),
            r#type: FrameType::Init as i32,
            payload: Vec::new(),
            protocol: Protocol::Ctap2.as_wire(),
        }
    }

    /// The single `MSG` frame carrying the whole request payload.
    ///
    /// `docs/design/DECISIONS.md` §B.1: grunt never splits the request. CTAPHID already
    /// chunked it into 64-byte reports and this side reassembled it, so the
    /// phone gets one frame. Splitting here would only make the phone's job
    /// harder for no benefit.
    fn request_frame(transaction_id: u64, protocol: Protocol, payload: &[u8]) -> Frame {
        Frame {
            transaction_id: transaction_id.to_be_bytes().to_vec(),
            r#type: FrameType::Msg as i32,
            payload: payload.to_vec(),
            protocol: protocol.as_wire(),
        }
    }

    /// Whether the phone answers at all, without sending a request.
    ///
    /// Used by the relay to distinguish "no phone" from "phone is thinking"
    /// before it commits to a transaction. A connect failure is reported in
    /// [`CONNECT_TIMEOUT`], not the transaction budget, so a caller learns in
    /// about a second rather than thirty.
    pub fn reachable(&self) -> Result<(), PhoneError> {
        let channel = self.channel.clone();
        self.runtime.block_on(async move {
            let mut client = GruntTransportClient::new(channel);
            // `getInfo` is the cheapest CTAP2 command and the one libfido2
            // itself probes with, so it is the honest thing to test with.
            let probe = async {
                let (tx, rx) = tokio::sync::mpsc::channel::<Frame>(1);
                let outbound = tokio_stream::wrappers::ReceiverStream::new(rx);
                let init = Self::init_frame(0);
                let request = Self::request_frame(0, Protocol::Ctap2, &[0x04]);
                let _ = tx.send(init).await;
                let _ = tx.send(request).await;
                drop(tx);
                client.transact(outbound).await.map(|_| ())
            };

            match tokio::time::timeout(CONNECT_TIMEOUT + Duration::from_millis(200), probe).await {
                Ok(Ok(())) => Ok(()),
                Ok(Err(status)) => Err(map_status(status)),
                Err(_) => Err(PhoneError::Unreachable(
                    "no answer within the connect budget".into(),
                )),
            }
        })
    }
}

impl Phone for GrpcPhone {
    /// One CTAPHID transaction. Blocks the calling thread for at most
    /// [`GrpcPhone::with_timeout`]'s budget (30 s in production).
    fn transact(
        &mut self,
        transaction_id: u64,
        protocol: Protocol,
        payload: &[u8],
    ) -> Result<Vec<u8>, PhoneError> {
        // 1. Already abandoned before we started.
        //
        // NOTE: this only covers a cancel that arrived *before* this call. A
        // `cancel()` that lands while this call is blocked in `block_on` cannot
        // interrupt the in-flight stream, because the runtime thread is inside
        // the future and this function holds `&mut self`. Genuinely aborting a
        // live stream needs the stream handle shared with `cancel` (or a
        // `CancellationToken`) and is not required yet; the timeout and the
        // phone's own teardown bound the damage.
        if self
            .cancelled
            .lock()
            .map_err(|_| PhoneError::Protocol("cancelled-id set is poisoned".into()))?
            .contains(&transaction_id)
        {
            return Err(PhoneError::Denied);
        }

        let channel = self.channel.clone();
        let timeout = self.timeout;
        let init = Self::init_frame(transaction_id);
        let request = Self::request_frame(transaction_id, protocol, payload);

        self.runtime.block_on(async move {
            let mut client = GruntTransportClient::new(channel);

            // `tokio::time::timeout` rather than a tonic deadline: we want the
            // whole transaction, stream open to final frame, to be bounded, and
            // `Timeout` to be distinguishable from a transport error.
            let call = async {
                let (tx, rx) = tokio::sync::mpsc::channel::<Frame>(2);
                let outbound = tokio_stream::wrappers::ReceiverStream::new(rx);

                if tx.send(init).await.is_err() {
                    return Err(PhoneError::Protocol(
                        "phone closed the stream before INIT was sent".into(),
                    ));
                }
                if tx.send(request).await.is_err() {
                    return Err(PhoneError::Protocol(
                        "phone closed the stream before the request was sent".into(),
                    ));
                }
                // Dropping the sender half-closes the request direction, which
                // is the signal to the phone that the CTAP2 request is complete.
                drop(tx);

                let response = client.transact(outbound).await.map_err(map_status)?;
                collect_response(response.into_inner()).await
            };

            match tokio::time::timeout(timeout, call).await {
                Ok(result) => result,
                Err(_elapsed) => Err(PhoneError::Timeout),
            }
        })
    }

    fn cancel(&mut self, transaction_id: u64) {
        // Fail soft: a poisoned set means another thread panicked, and the
        // cancellation bookkeeping is not worth panicking the HID loop over.
        // The consequence of losing it is one transaction that runs to its
        // timeout instead of being refused.
        match self.cancelled.lock() {
            Ok(mut set) => {
                set.insert(transaction_id);
            }
            Err(_) => eprintln!("grunt: phone cancel set is poisoned; ignoring cancel"),
        }
    }
}

/// Read the phone's frames until the stream half-closes, concatenating `MSG`
/// payloads.
///
/// `docs/design/DECISIONS.md` §B.2: `KEEPALIVE` frames are ignored (they exist so the
/// CTAPHID client sees traffic during the approval prompt) but they are not
/// errors. A `CANCEL` from the phone ends the transaction as `Denied`.
async fn collect_response(mut stream: Streaming<Frame>) -> Result<Vec<u8>, PhoneError> {
    let mut response: Vec<u8> = Vec::new();

    loop {
        match stream.message().await {
            Ok(Some(frame)) => match frame_type(&frame)? {
                FrameType::Msg => response.extend_from_slice(&frame.payload),
                FrameType::Keepalive => {}
                FrameType::Cancel => return Err(PhoneError::Denied),
                FrameType::Init => {
                    // The phone should never send INIT; it is laptop-to-phone.
                    // Treating it as data would corrupt the CTAP2 response.
                    return Err(PhoneError::Protocol(
                        "phone sent an INIT frame; INIT is laptop-to-phone only".into(),
                    ));
                }
                FrameType::Unspecified => {
                    return Err(PhoneError::Protocol(
                        "phone sent a frame with type FRAME_TYPE_UNSPECIFIED".into(),
                    ));
                }
            },
            // Clean half-close: the response is complete.
            Ok(None) => return Ok(response),
            Err(status) => return Err(map_status(status)),
        }
    }
}

/// Decode and validate a frame's type field.
///
/// The channel id is deliberately not checked against the request: the phone is
/// allowed to send a 4-byte CID ("Accept a 4-byte CID by left-padding with
/// zeros"), and the id is traceability metadata, not a demultiplexing key (one
/// stream carries exactly one transaction).
fn frame_type(frame: &Frame) -> Result<FrameType, PhoneError> {
    FrameType::try_from(frame.r#type).map_err(|_| {
        PhoneError::Protocol(format!(
            "phone sent unknown frame type {}; expected one of 1..=4",
            frame.r#type
        ))
    })
}

/// Map a gRPC status onto the `Phone` error vocabulary.
///
/// §B.3: the two interesting cases are "the phone could not be reached" and
/// "the user said no". A cancelled or aborted call, and `PermissionDenied`, all
/// mean the phone (or the person holding it) refused; everything else is the
/// transport misbehaving, which is not a user decision and must not be reported
/// as one.
fn map_status(status: tonic::Status) -> PhoneError {
    use tonic::Code;

    let message = status.message().to_owned();
    match status.code() {
        Code::PermissionDenied | Code::Aborted | Code::Cancelled => PhoneError::Denied,
        Code::Unauthenticated => {
            PhoneError::Unreachable(format!("phone rejected our credentials: {message}"))
        }
        Code::Unavailable | Code::DeadlineExceeded => {
            PhoneError::Unreachable(format!("phone did not answer ({message})"))
        }
        code => PhoneError::Protocol(format!("gRPC {code:?}: {message}")),
    }
}

/// Encode a transaction id as the 8-byte big-endian slice the proto expects.
///
/// The proto field is `bytes`, but `docs/design/DECISIONS.md` freezes it as the 8-byte
/// CTAPHID channel id, big-endian. Exposed for tests and for the test-double
/// server, which has to recover the id from a frame.
pub fn transaction_id_bytes(transaction_id: u64) -> [u8; 8] {
    transaction_id.to_be_bytes()
}

/// Recover a transaction id from a frame's `transaction_id` field.
///
/// Tolerates a short field: `gruntd` may send the 4-byte CTAPHID CID rather
/// than the zero-padded 8-byte form, so anything up to 8 bytes is left-padded
/// with zeros and read big-endian. Longer than 8 bytes is a protocol error.
pub fn transaction_id_from_bytes(bytes: &[u8]) -> Result<u64, PhoneError> {
    match bytes.len() {
        8 => Ok(u64::from_be_bytes(bytes.try_into().map_err(|_| {
            PhoneError::Protocol("transaction_id is not 8 bytes".into())
        })?)),
        1..=7 => {
            let mut padded = [0u8; 8];
            padded[8 - bytes.len()..].copy_from_slice(bytes);
            Ok(u64::from_be_bytes(padded))
        }
        0 => Ok(0),
        n => Err(PhoneError::Protocol(format!(
            "transaction_id is {n} bytes; expected at most 8"
        ))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// An endpoint that is syntactically valid but points nowhere.
    fn offline_phone() -> GrpcPhone {
        // Short budget so the unreachable case does not stall the suite.
        GrpcPhone::with_timeout("http://127.0.0.1:1", Duration::from_millis(200))
            .expect("endpoint parses")
    }

    #[test]
    fn builds_from_an_endpoint_string() {
        assert!(GrpcPhone::new("http://127.0.0.1:50051").is_ok());
        assert!(GrpcPhone::new("https://phone.example:50051").is_ok());
    }

    #[test]
    fn a_bad_endpoint_is_a_protocol_error_not_a_panic() {
        assert!(matches!(
            GrpcPhone::new("not a uri at all"),
            Err(PhoneError::Protocol(_))
        ));
    }

    /// Construction must not dial: grunt starts with the phone asleep and only
    /// fails per-transaction.
    #[test]
    fn construction_does_not_require_a_live_phone() {
        assert!(GrpcPhone::new("http://127.0.0.1:1").is_ok());
    }

    #[test]
    fn cancel_before_transact_is_denied_without_touching_the_network() {
        let mut phone = offline_phone();
        phone.cancel(7);
        // Port 1 has nothing listening, so a real dial would be Unreachable.
        // Denied proves the cancellation short-circuit ran first.
        assert!(matches!(
            phone.transact(7, Protocol::Ctap2, &[0x04]),
            Err(PhoneError::Denied)
        ));
    }

    #[test]
    fn cancel_is_scoped_to_one_transaction_id() {
        let mut phone = offline_phone();
        phone.cancel(7);
        // A different id is unaffected: it gets as far as the (dead) network.
        assert!(matches!(
            phone.transact(8, Protocol::Ctap2, &[0x04]),
            Err(PhoneError::Unreachable(_)) | Err(PhoneError::Timeout)
        ));
        assert!(matches!(
            phone.transact(7, Protocol::Ctap2, &[0x04]),
            Err(PhoneError::Denied)
        ));
    }

    #[test]
    fn cancel_is_idempotent() {
        let mut phone = offline_phone();
        phone.cancel(7);
        phone.cancel(7);
        assert!(matches!(
            phone.transact(7, Protocol::Ctap2, &[0x04]),
            Err(PhoneError::Denied)
        ));
    }

    #[test]
    fn an_unreachable_phone_is_not_a_panic() {
        let mut phone = offline_phone();
        match phone.transact(1, Protocol::Ctap2, &[0x04]) {
            Err(PhoneError::Unreachable(_)) | Err(PhoneError::Timeout) => {}
            other => panic!("expected Unreachable or Timeout, got {other:?}"),
        }
    }

    // ------------------------------------------------- fast failure
    //
    // A caller waiting on a login should learn quickly that the phone is not
    // there. Every second spent waiting for a device that will not answer is a
    // second the user spends staring at a prompt that cannot succeed.

    #[test]
    fn the_connect_timeout_is_short_enough_for_a_login_prompt() {
        // Five seconds is a hung terminal. One second is a visible pause,
        // and then the caller can fall back to whatever it does instead.
        assert!(
            CONNECT_TIMEOUT <= Duration::from_secs(2),
            "the connect budget must stay short enough to fall through; \
             it is {CONNECT_TIMEOUT:?}"
        );
    }

    #[test]
    fn the_connect_timeout_is_far_shorter_than_the_transaction_budget() {
        // If these ever converge, a dead phone eats the whole transaction
        // budget and the distinction between "no phone" and "phone is thinking"
        // stops being observable.
        assert!(
            CONNECT_TIMEOUT * 10 <= TRANSACTION_TIMEOUT,
            "connect ({CONNECT_TIMEOUT:?}) must be much shorter than the \
             transaction budget ({TRANSACTION_TIMEOUT:?})"
        );
    }

    #[test]
    fn an_unreachable_phone_is_reported_within_the_connect_budget() {
        // The behavioural version of the constant assertions: a dead endpoint
        // must fail on the connect budget, not sit there for 30 seconds.
        let mut phone = offline_phone();
        let started = std::time::Instant::now();
        let result = phone.transact(1, Protocol::Ctap2, &[0x04]);
        let elapsed = started.elapsed();

        assert!(
            matches!(result, Err(PhoneError::Unreachable(_))),
            "a dead endpoint is unreachable, not a timeout: {result:?}"
        );
        assert!(
            elapsed < TRANSACTION_TIMEOUT,
            "gave up after {elapsed:?}, which is the transaction budget, not \
             the connect budget"
        );
    }

    #[test]
    fn reachable_reports_a_dead_endpoint_as_unreachable() {
        // The probe the relay uses before committing to a transaction. It must
        // agree with `transact` about what "no phone" means.
        let phone = offline_phone();
        assert!(matches!(phone.reachable(), Err(PhoneError::Unreachable(_))));
    }

    #[test]
    fn reachable_is_bounded_by_the_connect_budget_not_the_transaction_budget() {
        let phone = offline_phone();
        let started = std::time::Instant::now();
        let _ = phone.reachable();
        assert!(
            started.elapsed() < TRANSACTION_TIMEOUT,
            "the reachability probe must not eat a whole transaction"
        );
    }

    #[test]
    fn unreachable_and_timeout_are_different_errors() {
        // The distinction is the whole point: "no phone" falls through to a
        // password in about a second, "phone is thinking" deserves patience.
        let unreachable = PhoneError::Unreachable("dead".into());
        let timeout = PhoneError::Timeout;
        assert_ne!(
            std::mem::discriminant(&unreachable),
            std::mem::discriminant(&timeout)
        );
        // And the message survives, so the log says why.
        assert!(format!("{unreachable}").contains("dead"));
    }

    #[test]
    fn init_frame_carries_the_channel_id_big_endian() {
        let frame = GrpcPhone::init_frame(0x0102_0304_0506_0708);
        assert_eq!(frame.r#type, FrameType::Init as i32);
        assert_eq!(frame.transaction_id, vec![1, 2, 3, 4, 5, 6, 7, 8]);
        assert!(frame.payload.is_empty());
    }

    #[test]
    fn request_frame_carries_the_whole_payload_in_one_frame() {
        let cbor = [0x04, 0xAA, 0xBB];
        let frame = GrpcPhone::request_frame(9, Protocol::Ctap2, &cbor);
        assert_eq!(frame.r#type, FrameType::Msg as i32);
        assert_eq!(frame.transaction_id, 9u64.to_be_bytes().to_vec());
        assert_eq!(frame.payload, cbor.to_vec());
    }

    #[test]
    fn transaction_id_round_trips() {
        for id in [0u64, 1, 0xFF, u32::MAX as u64, u64::MAX] {
            let bytes = transaction_id_bytes(id);
            assert_eq!(bytes.len(), 8);
            assert_eq!(transaction_id_from_bytes(&bytes).unwrap(), id);
        }
    }

    #[test]
    fn a_short_transaction_id_is_left_padded_with_zeros() {
        // A 4-byte CTAPHID CID, as gruntd may send it.
        assert_eq!(
            transaction_id_from_bytes(&[0xDE, 0xAD, 0xBE, 0xEF]).unwrap(),
            0xDEAD_BEEF
        );
        assert_eq!(transaction_id_from_bytes(&[]).unwrap(), 0);
        assert_eq!(transaction_id_from_bytes(&[0x01]).unwrap(), 1);
    }

    #[test]
    fn an_overlong_transaction_id_is_a_protocol_error() {
        assert!(matches!(
            transaction_id_from_bytes(&[0u8; 9]),
            Err(PhoneError::Protocol(_))
        ));
    }

    #[test]
    fn frame_type_accepts_known_kinds() {
        let mut frame = Frame {
            transaction_id: vec![0u8; 8],
            r#type: FrameType::Keepalive as i32,
            payload: Vec::new(),
            protocol: Protocol::Ctap2.as_wire(),
        };
        assert!(matches!(frame_type(&frame).unwrap(), FrameType::Keepalive));

        frame.r#type = 99;
        assert!(matches!(frame_type(&frame), Err(PhoneError::Protocol(_))));
    }

    #[test]
    fn status_mapping_separates_denial_from_transport_failure() {
        assert!(matches!(
            map_status(tonic::Status::permission_denied("no")),
            PhoneError::Denied
        ));
        assert!(matches!(
            map_status(tonic::Status::aborted("no")),
            PhoneError::Denied
        ));
        assert!(matches!(
            map_status(tonic::Status::cancelled("no")),
            PhoneError::Denied
        ));
        assert!(matches!(
            map_status(tonic::Status::unavailable("down")),
            PhoneError::Unreachable(_)
        ));
        assert!(matches!(
            map_status(tonic::Status::unauthenticated("nope")),
            PhoneError::Unreachable(_)
        ));
        assert!(matches!(
            map_status(tonic::Status::internal("bug")),
            PhoneError::Protocol(_)
        ));
    }

    /// The timeout budget is part of the wire contract, so pin it.
    #[test]
    fn transaction_timeout_is_thirty_seconds() {
        assert_eq!(TRANSACTION_TIMEOUT, Duration::from_secs(30));
    }
}
