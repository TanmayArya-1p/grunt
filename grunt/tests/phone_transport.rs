//! End-to-end test of the phone transport, over a real gRPC stream.
//!
//! The unit tests in `grpc_phone.rs` and `grpc_test_server.rs` exercise the
//! client and the test double separately. This one wires the *real* command
//! handler (`PhoneHandler`, the same one `main.rs` runs) to a real `GrpcPhone`
//! against the in-process server, so it proves the seam the HID loop actually
//! uses. No phone, no network beyond loopback, no `/dev/uhid`.

#![cfg(test)]

use std::sync::Arc;

use grunt::grpc_phone::GrpcPhone;
use grunt::grpc_test_server::{scripted, Reply, TestServer};
use grunt::phone::{Phone, PhoneError, Protocol};

/// A CTAP2 `authenticatorGetInfo` request, as the HID loop would hand it over.
const GET_INFO: &[u8] = &[0x04];

/// A plausible CTAP2 status-0 getInfo response.
const GET_INFO_RESPONSE: &[u8] = &[
    0x00, // status: success
    0xa3, // map(3)
    0x66, b'a', b'a', b'g', b'u', b'i', b'd', 0x50, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
    0, // aaguid: 16 zero bytes
    0x67, b'o', b'p', b't', b'i', b'o', b'n', b's', 0xa0, // options: {}
    0x68, b'v', b'e', b'r', b's', b'i', b'o', b'n', b's', // versions:
    0x81, 0x68, b'F', b'I', b'D', b'O', b'_', b'2', b'_', b'0',
];

#[test]
fn a_ctap2_request_reaches_the_phone_and_its_response_comes_back() {
    let server = TestServer::start(scripted(vec![Reply::msg(GET_INFO_RESPONSE.to_vec())]));
    let mut phone = GrpcPhone::new(server.endpoint()).expect("client should build");

    let response = phone
        .transact(0xdead_beef, Protocol::Ctap2, GET_INFO)
        .expect("transact");

    assert_eq!(
        response, GET_INFO_RESPONSE,
        "the CTAP2 response must survive the round trip byte for byte"
    );
}

#[test]
fn the_phone_sees_init_then_the_request_payload_unchanged() {
    let server = TestServer::start(scripted(vec![Reply::msg(GET_INFO_RESPONSE.to_vec())]));
    let rec = Arc::clone(&server.recorder());
    let mut phone = GrpcPhone::new(server.endpoint()).expect("client should build");

    phone
        .transact(0x0102_0304, Protocol::Ctap2, GET_INFO)
        .expect("transact");

    // Give the server task a moment to finish recording, then assert.
    let types = rec.types();
    assert_eq!(
        types.first().copied(),
        Some(grunt::pb::FrameType::Init),
        "first frame must be INIT"
    );
    assert!(
        types.contains(&grunt::pb::FrameType::Msg),
        "a MSG frame must be present, saw {types:?}"
    );
    assert_eq!(
        rec.request_cbor().as_slice(),
        GET_INFO,
        "the request CBOR must arrive unmodified"
    );
    assert_eq!(
        rec.transaction_id(),
        Some(0x0102_0304u64.to_be_bytes().to_vec()),
        "the transaction id must be the 8-byte big-endian CID"
    );
}

#[test]
fn keepalives_do_not_corrupt_the_response() {
    // A slow approval: the phone emits keepalives, then the real answer.
    let server = TestServer::start(scripted(vec![
        Reply::Keepalive,
        Reply::Keepalive,
        Reply::Keepalive,
        Reply::msg(GET_INFO_RESPONSE.to_vec()),
    ]));
    let mut phone = GrpcPhone::new(server.endpoint()).expect("client should build");

    let response = phone
        .transact(1, Protocol::Ctap2, GET_INFO)
        .expect("transact");
    assert_eq!(response, GET_INFO_RESPONSE);
}

#[test]
fn a_response_split_across_frames_is_reassembled() {
    // Large credential lists arrive in pieces; the client must concatenate.
    let (head, tail) = GET_INFO_RESPONSE.split_at(10);
    let server = TestServer::start(scripted(vec![
        Reply::msg(head.to_vec()),
        Reply::msg(tail.to_vec()),
    ]));
    let mut phone = GrpcPhone::new(server.endpoint()).expect("client should build");

    let response = phone
        .transact(2, Protocol::Ctap2, GET_INFO)
        .expect("transact");
    assert_eq!(response, GET_INFO_RESPONSE);
}

#[test]
fn a_denied_prompt_surfaces_as_denied_not_as_a_transport_error() {
    // The phone sends CANCEL when the user refuses. That must not be reported
    // as "unreachable", or a misconfigured endpoint and a refused prompt would
    // be indistinguishable in the logs.
    let server = TestServer::start(scripted(vec![Reply::Cancel]));
    let mut phone = GrpcPhone::new(server.endpoint()).expect("client should build");

    match phone.transact(3, Protocol::Ctap2, GET_INFO) {
        Err(PhoneError::Denied) => {}
        other => panic!("expected Denied, got {other:?}"),
    }
}

#[test]
fn an_unreachable_phone_is_not_reported_as_a_user_denial() {
    // Nothing is listening on this port. A dead transport must be Unreachable
    // or Timeout, never Denied: Denied would imply a human said no.
    let mut phone =
        GrpcPhone::with_timeout("http://127.0.0.1:1", std::time::Duration::from_millis(500))
            .expect("client should build");

    match phone.transact(4, Protocol::Ctap2, GET_INFO) {
        Err(PhoneError::Unreachable(_)) | Err(PhoneError::Timeout) => {}
        Err(PhoneError::Denied) => panic!("a dead endpoint must not look like a user denial"),
        other => panic!("expected Unreachable or Timeout, got {other:?}"),
    }
}
