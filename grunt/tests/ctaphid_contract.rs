//! The CTAPHID contract every `libfido2` client depends on.
//!
//! These tests exist because one bit in one response decides which protocol
//! every client uses, and getting it wrong fails in a way that looks like
//! broken hardware rather than a protocol mismatch.
//!
//! The chain, verified against libfido2's source:
//!
//! 1. On open, `fido_dev_open_rx()` sends CTAPHID `INIT` and reads the response
//!    into a `fido_ctap_info_t` (`src/dev.c`, `src/fido/types.h`).
//! 2. `fido_dev_is_fido2()` is `attr.flags & FIDO_CAP_CBOR`, and
//!    `FIDO_CAP_CBOR = 0x04` (`src/fido/param.h:101`).
//! 3. If that bit is set, libfido2 uses CTAP2 for everything after. If it is
//!    clear, it uses CTAP1/U2F instead.
//!
//! So that byte selects the protocol. We implement CTAP2 only. If the bit is
//! ever dropped, every client silently falls back to U2F, which we do not
//! speak, and the failure surfaces as "the key does not work" rather than
//! "the key advertised the wrong protocol".
//!
//! The capability byte is produced inside `soft-fido2-transport`, so these
//! tests drive the real handler rather than reading a constant of ours. That
//! also means they will catch a crate upgrade that changes it.

use soft_fido2_transport::ctaphid::{Cmd, Packet};
use soft_fido2_transport::handler::CommandHandler;

/// A handler that does nothing, so the tests exercise framing only.
struct NullHandler;

impl CommandHandler for NullHandler {
    fn handle_command(&mut self, _cmd: Cmd, _data: &[u8]) -> soft_fido2_transport::Result<Vec<u8>> {
        Ok(vec![0x00])
    }
}

/// The CTAPHID capability bit that selects CTAP2.
///
/// `FIDO_CAP_CBOR` in libfido2's `src/fido/param.h`. This is the single bit
/// that decides whether OpenSSH, the browsers and everything else built on
/// libfido2 use CTAP2 with us, or fall back to a U2F implementation we do not
/// have.
const FIDO_CAP_CBOR: u8 = 0x04;

/// Build a CTAPHID INIT request: CID, cmd 0x86, length 8, then an 8-byte nonce.
fn init_request(nonce: [u8; 8]) -> Packet {
    let mut pkt = [0u8; 64];
    pkt[0..4].copy_from_slice(&0xffff_ffffu32.to_be_bytes());
    pkt[4] = 0x80 | Cmd::Init as u8;
    pkt[5] = 0x00;
    pkt[6] = 0x08;
    pkt[7..15].copy_from_slice(&nonce);
    Packet::from_bytes(pkt)
}

/// Send INIT through the real handler and return the 17-byte response payload.
fn init_response() -> Vec<u8> {
    let mut handler = soft_fido2_transport::CtapHidHandler::new(NullHandler);
    let packets = handler
        .process_packet(init_request([
            0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88,
        ]))
        .expect("INIT must produce a response");

    let first = packets
        .first()
        .expect("INIT must produce at least one packet");
    let bytes = first.as_bytes();
    let len = ((bytes[5] as usize) << 8) | bytes[6] as usize;
    bytes[7..7 + len].to_vec()
}

#[test]
fn init_response_advertises_cbor() {
    // The load-bearing assertion. If this fails, every CTAP2 client silently
    // falls back to U2F and nothing works, with an error that blames the key.
    let payload = init_response();
    let caps = payload[16];

    assert_eq!(
        caps & FIDO_CAP_CBOR,
        FIDO_CAP_CBOR,
        "the CTAPHID INIT response does not advertise CBOR (caps = {caps:#04x}). \
         libfido2 will fall back to CTAP1/U2F, which grunt does not implement, so \
         every client will fail as though the key were broken. See this file's \
         module docs for the libfido2 code path."
    );
}

#[test]
fn init_response_has_the_documented_layout() {
    // 8 nonce + 4 cid + 1 protocol + 3 version + 1 caps = 17. libfido2 reads
    // this as a struct, so a change in shape is a change in behaviour.
    let payload = init_response();
    assert_eq!(
        payload.len(),
        17,
        "the INIT response must be 17 bytes; libfido2 parses it as fido_ctap_info_t"
    );
    assert_eq!(
        &payload[0..8],
        &[0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88],
        "nonce"
    );
    assert_eq!(payload[12], 2, "CTAPHID protocol version 2");
}

#[test]
fn init_echoes_the_nonce_and_allocates_a_channel() {
    // libfido2 matches the nonce to confirm the reply belongs to its request.
    // A wrong nonce would make it reject the device during open.
    let payload = init_response();
    assert_eq!(
        &payload[0..8],
        &[0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88]
    );

    let cid = u32::from_be_bytes([payload[8], payload[9], payload[10], payload[11]]);
    assert_ne!(
        cid, 0xffff_ffff,
        "the newly allocated channel must not be the broadcast id"
    );
}

#[test]
fn cbor_and_msg_are_distinct_commands() {
    // The laptop currently forwards both identically, which is wrong in a way
    // that is invisible until a client sends U2F. Pin the distinction so the
    // protocol tag added later has something to key on.
    //
    // 0x10 is CTAP2 over CBOR; 0x03 is a raw CTAP1/U2F APDU.
    assert_eq!(Cmd::Cbor as u8, 0x10);
    assert_eq!(Cmd::Msg as u8, 0x03);
    assert_ne!(Cmd::Cbor as u8, Cmd::Msg as u8);
}

// ---------------------------------------------------------------------------
// Protocol tagging
//
// grunt used to collapse CTAPHID CBOR (0x10, CTAP2) and MSG (0x03, CTAP1/U2F)
// into one opaque blob. The two are not interchangeable, so it now says which
// is which and the phone refuses CTAP1 cleanly. These pin that.
// ---------------------------------------------------------------------------

use grunt::phone::{Phone, Protocol, StubPhone};

/// The U2F status word for "instruction not supported", big-endian.
const SW_INS_NOT_SUPPORTED: [u8; 2] = [0x6d, 0x00];

#[test]
fn ctap2_requests_are_tagged_as_ctap2() {
    assert_eq!(Protocol::Ctap2.as_wire(), 1);
}

#[test]
fn ctap1_requests_are_tagged_as_ctap1() {
    assert_eq!(Protocol::Ctap1.as_wire(), 2);
}

#[test]
fn unspecified_is_never_a_protocol() {
    // 0 means unset in the proto, and must not be reachable from the Rust side.
    // A peer that omits the field has to be an error rather than a guess: the
    // two framings are not interchangeable.
    assert_ne!(Protocol::Ctap2.as_wire(), 0);
    assert_ne!(Protocol::Ctap1.as_wire(), 0);
}

#[test]
fn ctap1_is_refused_with_a_u2f_status_word_not_a_ctap2_error() {
    // This is the whole point of the tag. A client that sends a U2F APDU gets
    // 0x6D00, which is what U2F defines for an unsupported instruction, rather
    // than two bytes of CTAP2 status that it would misread.
    let mut phone = StubPhone::new();
    let response = phone
        .transact(1, Protocol::Ctap1, &[0x00, 0x01, 0x00, 0x00])
        .expect("a refusal is a response, not a transport error");

    assert_eq!(
        response, SW_INS_NOT_SUPPORTED,
        "CTAP1 must be refused with SW_INS_NOT_SUPPORTED (0x6D00)"
    );
}

#[test]
fn ctap2_get_info_still_succeeds() {
    // The refusal must not have swallowed the working path.
    let mut phone = StubPhone::new();
    let response = phone
        .transact(1, Protocol::Ctap2, &[0x04])
        .expect("getInfo must succeed");
    assert_eq!(response[0], 0x00, "CTAP2 status success");
}
