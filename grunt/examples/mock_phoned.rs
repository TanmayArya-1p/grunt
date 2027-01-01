//! A stand-in `gruntd`, for testing the laptop side before the phone exists.
//!
//! Serves `GruntTransport.Transact` on a local port and answers
//! `authenticatorGetInfo` with a canned canonical-CBOR response, so the whole
//! daemon path , `grunt` binary, CTAPHID, gRPC , can be exercised with no
//! phone, no tailnet and no mTLS.
//!
//! It is a test fixture, not an authenticator. It holds no keys and signs
//! nothing; every command other than `getInfo` is refused.
//!
//! Run it with the `test-support` feature:
//!
//! ```sh
//! cargo run --features test-support --example mock_phoned -- 127.0.0.1:50051
//! ```
//!
//! then point the daemon at it:
//!
//! ```sh
//! GRUNT_PHONE_ENDPOINT=http://127.0.0.1:50051 sudo -E ./target/debug/grunt
//! ```

use std::net::SocketAddr;

use grunt::pb::grunt_transport_server::{GruntTransport, GruntTransportServer};
use grunt::pb::{Frame, FrameType};
use grunt::phone::Protocol;
use tokio::sync::mpsc;
use tokio_stream::wrappers::{ReceiverStream, TcpListenerStream};
use tokio_stream::StreamExt;

/// CTAP2 `authenticatorGetInfo`.
const CTAP_GET_INFO: u8 = 0x04;

/// A minimal, *canonical* getInfo response.
///
/// Key order matters: CTAP2 requires map keys sorted by encoded length, then
/// lexically. Chrome rejects the whole response otherwise, which is how the
/// original bug in `StubPhone` was found. Here that is `aaguid`(6),
/// `options`(7), `versions`(8).
fn get_info_response() -> Vec<u8> {
    let mut out = vec![
        0x00, // CTAP2 status: success
        0xa3, // map(3)
    ];

    out.extend_from_slice(&[0x66]);
    out.extend_from_slice(b"aaguid");
    out.push(0x50);
    out.extend_from_slice(&[0u8; 16]);

    out.extend_from_slice(&[0x67]);
    out.extend_from_slice(b"options");
    out.push(0xa0);

    out.extend_from_slice(&[0x68]);
    out.extend_from_slice(b"versions");
    out.extend_from_slice(&[0x81, 0x68]);
    out.extend_from_slice(b"FIDO_2_0");

    out
}

/// How the mock answers a request. Only getInfo is implemented, on purpose.
fn answer(request: &[u8]) -> Vec<u8> {
    match request.first() {
        Some(&CTAP_GET_INFO) => get_info_response(),
        // CTAP2 status 0x01 is CTAP1_ERR_INVALID_COMMAND. Refusing is correct:
        // the mock must never look like a working authenticator.
        Some(_) => vec![0x01],
        None => vec![0x02], // CTAP2_ERR_INVALID_CBOR
    }
}

struct MockPhone;

#[tonic::async_trait]
impl GruntTransport for MockPhone {
    type TransactStream = ReceiverStream<Result<Frame, tonic::Status>>;

    async fn transact(
        &self,
        request: tonic::Request<tonic::Streaming<Frame>>,
    ) -> Result<tonic::Response<Self::TransactStream>, tonic::Status> {
        let mut inbound = request.into_inner();
        let (tx, rx) = mpsc::channel(4);

        tokio::spawn(async move {
            let mut cbor: Vec<u8> = Vec::new();
            let mut tid: Vec<u8> = Vec::new();

            while let Some(frame) = inbound.next().await {
                let Ok(frame) = frame else { break };
                tid = frame.transaction_id.clone();
                match FrameType::try_from(frame.r#type) {
                    Ok(FrameType::Msg) => cbor.extend_from_slice(&frame.payload),
                    Ok(FrameType::Init) | Ok(FrameType::Keepalive) => {}
                    Ok(FrameType::Cancel) => return,
                    _ => {
                        let _ = tx
                            .send(Err(tonic::Status::invalid_argument(
                                "unsupported or unspecified frame type",
                            )))
                            .await;
                        return;
                    }
                }
            }

            eprintln!(
                "mock_phoned: request {} bytes (cmd {:#04x})",
                cbor.len(),
                cbor.first().copied().unwrap_or(0)
            );

            let response = answer(&cbor);
            let _ = tx
                .send(Ok(Frame {
                    transaction_id: tid,
                    r#type: FrameType::Msg as i32,
                    payload: response,
                    // The mock answers CTAP2 only; it does not inspect the
                    // inbound protocol tag.
                    protocol: Protocol::Ctap2.as_wire(),
                }))
                .await;
        });

        Ok(tonic::Response::new(ReceiverStream::new(rx)))
    }
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let addr: SocketAddr = std::env::args()
        .nth(1)
        .unwrap_or_else(|| "127.0.0.1:50051".to_string())
        .parse()?;

    let listener = tokio::net::TcpListener::bind(addr).await?;
    let bound = listener.local_addr()?;
    eprintln!("mock_phoned: serving GruntTransport on http://{bound}");
    eprintln!("mock_phoned: answers getInfo only; holds no keys");

    tonic::transport::Server::builder()
        .add_service(GruntTransportServer::new(MockPhone))
        .serve_with_incoming(TcpListenerStream::new(listener))
        .await?;

    Ok(())
}
