//! An in-process `GruntTransport` server for testing `GrpcPhone`.
//!
//! Test-only: this module is compiled under `#[cfg(test)]` and never linked
//! into the shipped binary. It lets the whole gRPC client path be exercised
//! with **no phone, no network, no mTLS** — it binds an ephemeral port on
//! `127.0.0.1` and speaks the real wire contract from `proto/grunt.proto`
//! over the generated `crate::pb` types, so a passing suite proves the client
//! frames, concatenates and times out exactly as the frozen interface says.
//!
//! ## Scripting the phone side
//!
//! A test supplies a handler that runs once per `Transact` stream. The handler
//! gets a [`Call`] handle and can:
//!
//! * read the frames the client sent, as they arrive ([`Call::next_frame`]);
//! * push scripted frames back ([`Call::send`]) — any mix of `KEEPALIVE`,
//!   `MSG`, `CANCEL`;
//! * fail the call with a gRPC status ([`Call::fail_now`]);
//! * return without responding at all, to exercise client timeouts.
//!
//! Everything the client sent is also recorded in the shared [`Recorder`], so
//! a test can assert on it after the call returns.

// The module-level gate is in `lib.rs`: compiled for the crate's own tests, or
// for integration tests with the `test-support` feature on. Not both here, or
// the integration tests would not see it.

use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use tokio::sync::mpsc;
use tokio_stream::wrappers::ReceiverStream;
use tonic::{Request, Response, Status, Streaming};

use crate::pb::grunt_transport_server::{GruntTransport, GruntTransportServer};
use crate::pb::{Frame, FrameType as Type};
use crate::phone::Protocol;

// ---------------------------------------------------------------------------
// Scripting types
// ---------------------------------------------------------------------------

/// A single scripted frame the phone side will emit.
#[derive(Debug, Clone)]
pub enum Reply {
    /// Emit a frame of the given type with the given payload.
    Frame(Type, Vec<u8>),
    /// Emit an `MSG` frame carrying `payload` (the common case).
    Msg(Vec<u8>),
    /// Emit a `KEEPALIVE` frame (empty payload).
    Keepalive,
    /// Emit a `CANCEL` frame (empty payload).
    Cancel,
    /// Wait this long before the *next* scripted reply is emitted.
    Sleep(Duration),
    /// Fail the whole RPC with this gRPC status code and message.
    Status(i32, String),
    /// Do nothing more on this stream (client sees no response => timeout).
    Hang,
}

impl Reply {
    /// The CTAP2 response shortcut: one `MSG` frame with the given bytes.
    pub fn msg(payload: impl Into<Vec<u8>>) -> Self {
        Reply::Msg(payload.into())
    }

    /// `n` keepalive frames, then an `MSG` with the response — the shape the
    /// phone produces while the approval prompt is open.
    pub fn keepalives_then_msg(n: usize, payload: impl Into<Vec<u8>>) -> Vec<Self> {
        let mut out = vec![Reply::Keepalive; n];
        out.push(Reply::Msg(payload.into()));
        out
    }
}

/// What the server should do for one `Transact` call.
///
/// The handler runs on the server's runtime with a [`Call`] handle; it may
/// consume frames from the client before replying, which is what the
/// `init-then-one-msg` test does.
pub type Handler = Arc<dyn Fn(Call) + Send + Sync + 'static>;

// ---------------------------------------------------------------------------
// Recorder: everything the client sent, kept for assertions
// ---------------------------------------------------------------------------

/// Shared log of every frame any client sent to the test server.
#[derive(Default)]
pub struct Recorder {
    frames: Mutex<Vec<Frame>>,
}

impl Recorder {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    fn push(&self, frame: Frame) {
        self.frames.lock().unwrap().push(frame);
    }

    /// Every frame received, in arrival order.
    pub fn frames(&self) -> Vec<Frame> {
        self.frames.lock().unwrap().clone()
    }

    /// The frame types received, in arrival order.
    pub fn types(&self) -> Vec<Type> {
        self.frames()
            .iter()
            .map(|f| Type::try_from(f.r#type).unwrap_or(Type::Unspecified))
            .collect()
    }

    /// The `MSG` payloads received, concatenated — i.e. the complete request
    /// CBOR the client sent.
    pub fn request_cbor(&self) -> Vec<u8> {
        let mut out = Vec::new();
        for f in self.frames() {
            if f.r#type == Type::Msg as i32 {
                out.extend_from_slice(&f.payload);
            }
        }
        out
    }

    /// The transaction id (8-byte CID) of the first frame, if any.
    pub fn transaction_id(&self) -> Option<Vec<u8>> {
        self.frames().first().map(|f| f.transaction_id.clone())
    }

    /// How many frames of the given type arrived.
    pub fn count(&self, ty: Type) -> usize {
        self.types().iter().filter(|t| **t == ty).count()
    }
}

// ---------------------------------------------------------------------------
// Call: the server-side handle given to the handler
// ---------------------------------------------------------------------------

/// One in-flight `Transact` call. The handler uses this to read the client's
/// frames and to script the phone's replies.
pub struct Call {
    incoming: Streaming<Frame>,
    out_tx: mpsc::Sender<Result<Frame, Status>>,
    recorder: Arc<Recorder>,
    transaction_id: Vec<u8>,
    /// Set synchronously by the handler to fail the RPC before any stream is
    /// returned; checked by the service after the handler runs.
    early_failure: Arc<Mutex<Option<Status>>>,
}

impl Call {
    /// The transaction id of the call's first frame (empty until one arrives).
    pub fn transaction_id(&self) -> &[u8] {
        &self.transaction_id
    }

    /// Fail the whole RPC with a gRPC status, before any stream is returned.
    pub fn fail_now(&self, code: tonic::Code, message: &str) {
        *self.early_failure.lock().unwrap() = Some(Status::new(code, message.to_string()));
    }

    /// Read the next frame the client sent, or `None` at end of stream.
    pub async fn next_frame(&mut self) -> Option<Frame> {
        match self.incoming.message().await {
            Ok(Some(frame)) => {
                if self.transaction_id.is_empty() {
                    self.transaction_id = frame.transaction_id.clone();
                }
                self.recorder.push(frame.clone());
                Some(frame)
            }
            _ => None,
        }
    }

    /// Read frames until the client half-closes; records them all.
    pub async fn drain(&mut self) -> Vec<Frame> {
        let mut out = Vec::new();
        while let Some(f) = self.next_frame().await {
            out.push(f);
        }
        out
    }

    /// Push a scripted reply onto the response stream.
    pub async fn send(&mut self, reply: Reply) -> Result<(), Status> {
        if let Reply::Status(code, message) = reply {
            return Err(Status::new(tonic::Code::from_i32(code), message));
        }
        let frame = match reply {
            Reply::Frame(ty, payload) => self.mk(ty, payload),
            Reply::Msg(payload) => self.mk(Type::Msg, payload),
            Reply::Keepalive => self.mk(Type::Keepalive, Vec::new()),
            Reply::Cancel => self.mk(Type::Cancel, Vec::new()),
            Reply::Sleep(_) | Reply::Hang => return Ok(()),
            Reply::Status(..) => unreachable!(),
        };
        self.out_tx
            .send(Ok(frame))
            .await
            .map_err(|_| Status::cancelled("client closed the stream"))
    }

    /// Emit a `CANCEL` frame for this call.
    pub async fn cancel(mut self) -> Result<(), Status> {
        self.send(Reply::Cancel).await
    }

    /// Emit a gRPC error, aborting the call.
    pub async fn fail(self, code: tonic::Code, message: &str) -> Result<(), Status> {
        Err(Status::new(code, message.to_string()))
    }

    fn mk(&self, ty: Type, payload: Vec<u8>) -> Frame {
        Frame {
            transaction_id: self.transaction_id.clone(),
            r#type: ty as i32,
            payload,
            // The test double is a CTAP2 authenticator; the server does not
            // inspect the field on the way out.
            protocol: Protocol::Ctap2.as_wire(),
        }
    }
}

// ---------------------------------------------------------------------------
// Scripted helpers
// ---------------------------------------------------------------------------

/// A handler that replies with the given scripted frames once it has seen the
/// client's `INIT` and its first `MSG`.
pub fn scripted(replies: Vec<Reply>) -> Handler {
    Arc::new(move |mut call: Call| {
        let replies = replies.clone();
        tokio::spawn(async move {
            // Wait for the client's request, then reply.
            while let Some(f) = call.next_frame().await {
                if f.r#type == Type::Msg as i32 {
                    break;
                }
            }
            for reply in replies {
                match reply {
                    Reply::Sleep(d) => {
                        tokio::time::sleep(d).await;
                    }
                    Reply::Hang => {
                        // Hold the stream open but never answer.
                        std::future::pending::<()>().await;
                    }
                    Reply::Status(code, message) => {
                        let _ = call
                            .out_tx
                            .send(Err(Status::new(tonic::Code::from_i32(code), message)))
                            .await;
                        return;
                    }
                    other => {
                        if call.send(other).await.is_err() {
                            return;
                        }
                    }
                }
            }
            // Returning half-closes the stream, which is the normal response end.
        });
    })
}

/// A handler that never responds at all (for timeout tests).
pub fn silent() -> Handler {
    Arc::new(move |call: Call| {
        tokio::spawn(async move {
            // Keep `call` alive so the response stream stays open.
            let _keep = call;
            std::future::pending::<()>().await;
        });
    })
}

/// A handler that fails the whole RPC immediately with the given status.
pub fn failing(code: tonic::Code, message: &'static str) -> Handler {
    Arc::new(move |call: Call| {
        call.fail_now(code, message);
    })
}

// ---------------------------------------------------------------------------
// The server
// ---------------------------------------------------------------------------

/// An in-process test double for `gruntd`'s `GruntTransport` service.
pub struct TestServer {
    endpoint: String,
    recorder: Arc<Recorder>,
    shutdown: Option<tokio::sync::oneshot::Sender<()>>,
    thread: Option<std::thread::JoinHandle<()>>,
}

impl TestServer {
    /// Start the server on an ephemeral `127.0.0.1` port and return it.
    ///
    /// The server runs on its own current-thread tokio runtime in a background
    /// thread; `Drop` signals shutdown and joins, so no port or task leaks.
    pub fn start(handler: Handler) -> Self {
        let recorder = Recorder::new();
        let (shutdown_tx, shutdown_rx) = tokio::sync::oneshot::channel::<()>();

        let (addr_tx, addr_rx) = std::sync::mpsc::channel::<SocketAddr>();
        let rec = recorder.clone();

        let thread = std::thread::Builder::new()
            .name("grunt-test-server".into())
            .spawn(move || {
                let rt = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                    .expect("test server runtime");

                rt.block_on(async move {
                    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
                        .await
                        .expect("bind ephemeral port");
                    let addr = listener.local_addr().expect("local addr");
                    addr_tx.send(addr).expect("report bound address");

                    let incoming = tokio_stream::wrappers::TcpListenerStream::new(listener);
                    let svc = GruntTransportServer::new(TestService {
                        handler,
                        recorder: rec,
                    });

                    let _ = tonic::transport::Server::builder()
                        .add_service(svc)
                        .serve_with_incoming_shutdown(incoming, async {
                            let _ = shutdown_rx.await;
                        })
                        .await;
                });
            })
            .expect("spawn test server thread");

        let addr = addr_rx.recv().expect("test server address");
        Self {
            endpoint: format!("http://{addr}"),
            recorder,
            shutdown: Some(shutdown_tx),
            thread: Some(thread),
        }
    }

    /// The `http://host:port` endpoint to hand to `GrpcPhone::new`.
    pub fn endpoint(&self) -> &str {
        &self.endpoint
    }

    /// The shared record of every frame the client sent.
    pub fn recorder(&self) -> Arc<Recorder> {
        self.recorder.clone()
    }
}

impl Drop for TestServer {
    fn drop(&mut self) {
        if let Some(tx) = self.shutdown.take() {
            let _ = tx.send(());
        }
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

// ---------------------------------------------------------------------------
// The generated service impl
// ---------------------------------------------------------------------------

struct TestService {
    handler: Handler,
    recorder: Arc<Recorder>,
}

#[tonic::async_trait]
impl GruntTransport for TestService {
    type TransactStream = ReceiverStream<Result<Frame, Status>>;

    async fn transact(
        &self,
        request: Request<Streaming<Frame>>,
    ) -> Result<Response<Self::TransactStream>, Status> {
        let (out_tx, out_rx) = mpsc::channel(16);
        let early_failure: Arc<Mutex<Option<Status>>> = Arc::new(Mutex::new(None));
        let call = Call {
            incoming: request.into_inner(),
            out_tx,
            recorder: self.recorder.clone(),
            transaction_id: Vec::new(),
            early_failure: early_failure.clone(),
        };
        (self.handler)(call);

        if let Some(status) = early_failure.lock().unwrap().take() {
            return Err(status);
        }
        Ok(Response::new(ReceiverStream::new(out_rx)))
    }
}

// ---------------------------------------------------------------------------
// The behavioural contracts for GrpcPhone
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use crate::grpc_phone::{transaction_id_bytes, GrpcPhone};
    use crate::phone::{Phone, PhoneError};

    /// A transaction id used throughout; any 8-byte CID works.
    const CID: u64 = 0x0102_0304_0506_0708;

    /// 1. Happy path: the phone answers with a two-frame `MSG` response across
    ///    the stream; the client must concatenate and return the exact bytes.
    #[test]
    fn response_is_concatenated_across_msg_frames() {
        let server = TestServer::start(scripted(vec![
            Reply::msg(b"hello, ".to_vec()),
            Reply::msg(b"world".to_vec()),
        ]));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        let response = phone
            .transact(CID, Protocol::Ctap2, &[0x04])
            .expect("transact succeeds");

        assert_eq!(response, b"hello, world");
    }

    /// 2. The client's request shape is frozen: `INIT` first, then exactly one
    ///    `MSG` carrying the whole request, both with the 8-byte big-endian
    ///    transaction id, and no third frame.
    #[test]
    fn client_sends_init_then_exactly_one_msg() {
        let request = vec![0x04, 0xAA, 0xBB, 0xCC];
        let server = TestServer::start(scripted(vec![Reply::msg(b"ok".to_vec())]));
        let recorder = server.recorder();

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        let _ = phone
            .transact(CID, Protocol::Ctap2, &request)
            .expect("transact succeeds");

        let frames = recorder.frames();
        assert_eq!(
            frames.len(),
            2,
            "expected INIT then one MSG, got {frames:?}"
        );

        assert_eq!(frames[0].r#type, Type::Init as i32);
        assert!(frames[0].payload.is_empty(), "INIT carries no payload");

        assert_eq!(frames[1].r#type, Type::Msg as i32);
        assert_eq!(frames[1].payload, request, "the whole request in one MSG");

        let expected_id = transaction_id_bytes(CID).to_vec();
        assert_eq!(frames[0].transaction_id, expected_id);
        assert_eq!(frames[1].transaction_id, expected_id);

        // No further frames once the request is out.
        assert_eq!(recorder.count(Type::Init), 1);
        assert_eq!(recorder.count(Type::Msg), 1);
        assert_eq!(recorder.request_cbor(), request);
    }

    /// 3. `KEEPALIVE` frames are transport noise: the client ignores them and
    ///    still returns the response payload that follows.
    #[test]
    fn keepalives_are_ignored_then_response_returned() {
        let server = TestServer::start(scripted(Reply::keepalives_then_msg(
            5,
            b"kept-alive".to_vec(),
        )));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        let response = phone
            .transact(CID, Protocol::Ctap2, &[0x04])
            .expect("transact succeeds despite keepalives");

        assert_eq!(response, b"kept-alive");
    }

    /// 4. A phone that never answers must surface as `Timeout`, not a hang and
    ///    not a panic. The client's budget is overridden to keep the test fast.
    ///
    ///    REQUIRES `GrpcPhone::with_timeout(endpoint, Duration)`: the shipped
    ///    timeout is a 30 s constant, which no test can wait for.
    #[test]
    fn a_silent_phone_times_out() {
        let server = TestServer::start(silent());

        let mut phone = GrpcPhone::with_timeout(server.endpoint(), Duration::from_millis(200))
            .expect("client builds");

        match phone.transact(CID, Protocol::Ctap2, &[0x04]) {
            Err(PhoneError::Timeout) => {}
            other => panic!("expected Timeout, got {other:?}"),
        }
    }

    /// 5. A cancelled transaction id is refused as `Denied`. The `cancel` lands
    ///    before the next `transact` on that id (the client's documented
    ///    pre-cancellation semantics); a different id is unaffected.
    #[test]
    fn a_cancelled_id_is_denied() {
        let server = TestServer::start(scripted(vec![Reply::msg(b"ok".to_vec())]));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        phone.cancel(CID);

        match phone.transact(CID, Protocol::Ctap2, &[0x04]) {
            Err(PhoneError::Denied) => {}
            other => panic!("expected Denied after cancel, got {other:?}"),
        }
    }

    /// A phone that half-closes with no `MSG` at all is an empty response, not
    /// an error: the response payload is the concatenation of zero frames.
    #[test]
    fn an_empty_response_is_ok() {
        let server = TestServer::start(scripted(vec![]));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        let response = phone
            .transact(CID, Protocol::Ctap2, &[0x04])
            .expect("empty response is ok");
        assert!(response.is_empty());
    }

    /// A phone that fails the RPC is a transport error (`Unreachable`), never a
    /// panic, and never mistaken for a user denial.
    #[test]
    fn a_failed_rpc_is_unreachable() {
        let server = TestServer::start(failing(tonic::Code::Unavailable, "phone down"));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        match phone.transact(CID, Protocol::Ctap2, &[0x04]) {
            Err(PhoneError::Unreachable(_)) => {}
            other => panic!("expected Unreachable, got {other:?}"),
        }
    }

    /// A phone that cancels the stream maps to `Denied` (the user said no).
    #[test]
    fn a_stream_cancel_from_the_phone_is_denied() {
        let server = TestServer::start(scripted(vec![Reply::Cancel]));

        let mut phone = GrpcPhone::new(server.endpoint()).expect("client builds");
        match phone.transact(CID, Protocol::Ctap2, &[0x04]) {
            Err(PhoneError::Denied) => {}
            other => panic!("expected Denied, got {other:?}"),
        }
    }

    /// The server binds an ephemeral port, so two servers never collide and the
    /// reported endpoint is really listening.
    #[test]
    fn servers_use_distinct_ephemeral_ports() {
        let a = TestServer::start(scripted(vec![]));
        let b = TestServer::start(scripted(vec![]));
        assert_ne!(a.endpoint(), b.endpoint());
        assert!(a.endpoint().starts_with("http://127.0.0.1:"));
    }
}
