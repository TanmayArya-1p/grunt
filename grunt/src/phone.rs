//! The seam between CTAPHID (laptop) and CTAP2 (phone).
//!
//! `grunt` frames 64-byte HID reports; something has to turn the reassembled
//! CBOR into a response. In production that "something" is `gruntd` on the
//! phone, over a gRPC stream. Here it is a trait so the two can be swapped:
//! `StubPhone` answers locally while the phone side does not exist yet, and
//! `GrpcPhone` (step 3) forwards over the tailnet.

use std::sync::Mutex;

/// Which framing a request uses.
///
/// The CTAPHID layer distinguishes these and grunt used to discard the
/// distinction, which meant a U2F client had its APDU parsed as CTAP2 and got a
/// confusing protocol error rather than an honest refusal. Tagging it lets the
/// phone route, and lets the relay refuse what it cannot carry.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Protocol {
    /// CTAP2 over CTAPHID_CBOR (0x10). Everything real uses this.
    Ctap2,
    /// CTAP1/U2F over CTAPHID_MSG (0x03). Not implemented anywhere.
    Ctap1,
}

impl Protocol {
    /// The value `proto/grunt.proto` uses. Must match the `Protocol` enum there.
    pub fn as_wire(self) -> i32 {
        match self {
            Protocol::Ctap2 => 1,
            Protocol::Ctap1 => 2,
        }
    }
}

/// One authentication transaction: request bytes in, response bytes out.
///
/// Mirrors `service GruntTransport { rpc Transact(stream Frame) ... }` in
/// `proto/grunt.proto`. The transaction id is the CTAPHID channel id, 8 bytes
/// big-endian on the wire.
pub trait Phone {
    /// Send one request and block until the phone answers.
    ///
    /// Implementations must be cancellable: the CTAPHID layer can ask for a
    /// transaction to be abandoned while the phone prompt is still open.
    fn transact(
        &mut self,
        transaction_id: u64,
        protocol: Protocol,
        payload: &[u8],
    ) -> Result<Vec<u8>, PhoneError>;

    /// Abandon an in-flight transaction. Idempotent.
    fn cancel(&mut self, transaction_id: u64);
}

#[derive(Debug)]
pub enum PhoneError {
    /// The phone could not be reached at all: tailnet down, host unreachable,
    /// or nothing listening. Distinct from [PhoneError::Timeout], which means
    /// the connection was made but no answer came.
    ///
    /// The distinction matters at a `sudo` prompt: an unreachable phone should
    /// fall through to the password in about a second, whereas a phone that is
    /// mid-approval deserves patience.
    Unreachable(String),
    /// The phone refused or the user denied the prompt.
    Denied,
    /// The connection was made but no answer arrived before the timeout. The
    /// phone may still be showing a prompt.
    Timeout,
    /// The phone answered with something we could not interpret.
    Protocol(String),
}

impl std::fmt::Display for PhoneError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            PhoneError::Unreachable(m) => write!(f, "phone unreachable: {m}"),
            PhoneError::Denied => write!(f, "user denied the request"),
            PhoneError::Timeout => write!(f, "phone did not answer in time"),
            PhoneError::Protocol(m) => write!(f, "protocol error: {m}"),
        }
    }
}

impl std::error::Error for PhoneError {}

/// A `Phone` that answers CTAP2 locally, for bringing up the HID layer before
/// the phone exists.
///
/// It understands exactly one command: `authenticatorGetInfo` (CTAP2 command
/// byte `0x04`), answered with a canned but structurally valid response. Every
/// other command fails closed. It is a test double, not an authenticator — do
/// not point a browser at it and expect a credential.
pub struct StubPhone {
    cancelled: Mutex<Vec<u64>>,
}

impl StubPhone {
    pub fn new() -> Self {
        Self {
            cancelled: Mutex::new(Vec::new()),
        }
    }
}

impl Default for StubPhone {
    fn default() -> Self {
        Self::new()
    }
}

/// CTAP2 `authenticatorGetInfo` command byte.
const CTAP_GET_INFO: u8 = 0x04;

/// A minimal `authenticatorGetInfo` response: a CBOR map with `aaguid`,
/// `options` and `versions`, which is the shape every client expects.
///
/// Encoded by hand because grunt must not grow a CBOR dependency — it does not
/// parse CBOR in production, only this stub does, and only to say hello.
///
/// Keys are in **canonical CTAP2 order**: by encoded key length first, then
/// byte-wise lexical. Chrome enforces this and drops the whole response with
/// "Map keys must be strictly monotonically increasing based on byte length and
/// then by byte-wise lexical order" if it is wrong. Hence aaguid(6), options(7),
/// versions(8) — *not* the order the fields are usually written in.
///
/// aaguid here is deliberately all-zero: it is the "unset" value, not an
/// invented vendor identity.
fn stub_get_info() -> Vec<u8> {
    let mut out = vec![
        0x00, // CTAP2 status: success
        0xA3, // map(3)
    ];

    // "aaguid": 16 zero bytes
    out.extend_from_slice(&[0x66]); // text(6)
    out.extend_from_slice(b"aaguid");
    out.push(0x50); // bytes(16)
    out.extend_from_slice(&[0u8; 16]);

    // "options": {}
    out.extend_from_slice(&[0x67]); // text(7)
    out.extend_from_slice(b"options");
    out.push(0xA0); // map(0)

    // "versions": ["FIDO_2_0"]
    out.extend_from_slice(&[0x68]); // text(8)
    out.extend_from_slice(b"versions");
    out.extend_from_slice(&[0x81, 0x68]); // array(1), text(8)
    out.extend_from_slice(b"FIDO_2_0");

    out
}

impl Phone for StubPhone {
    fn transact(
        &mut self,
        transaction_id: u64,
        protocol: Protocol,
        payload: &[u8],
    ) -> Result<Vec<u8>, PhoneError> {
        if self.cancelled.lock().unwrap().contains(&transaction_id) {
            return Err(PhoneError::Denied);
        }

        // The stub is a CTAP2 authenticator, so it refuses CTAP1 the same way
        // the real phone does. Modelling that here means the relay's refusal
        // path is exercised even with no phone attached.
        if protocol == Protocol::Ctap1 {
            return Ok(vec![0x6d, 0x00]);
        }

        match payload.first() {
            Some(&CTAP_GET_INFO) => Ok(stub_get_info()),
            Some(other) => Err(PhoneError::Protocol(format!(
                "stub phone only implements getInfo (0x04), got {other:#04x}"
            ))),
            None => Err(PhoneError::Protocol("empty CTAP2 request".into())),
        }
    }

    fn cancel(&mut self, transaction_id: u64) {
        self.cancelled.lock().unwrap().push(transaction_id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn get_info_succeeds() {
        let mut p = StubPhone::new();
        let resp = p
            .transact(1, Protocol::Ctap2, &[CTAP_GET_INFO])
            .expect("getInfo");
        assert_eq!(resp[0], 0x00, "CTAP2 status byte must be success");
        assert_eq!(resp[1], 0xA3, "expected a 3-entry CBOR map");
    }

    /// CTAP2 requires canonical CBOR: map keys sorted by encoded length, then
    /// lexically. Chrome rejects the whole response otherwise, with "Map keys
    /// must be strictly monotonically increasing...". This pins the order so a
    /// future edit cannot quietly reintroduce the bug.
    #[test]
    fn get_info_keys_are_canonical() {
        let mut p = StubPhone::new();
        let resp = p
            .transact(1, Protocol::Ctap2, &[CTAP_GET_INFO])
            .expect("getInfo");

        // Walk the map and collect each key. Offsets are hand-computed from the
        // encoding above; the test fails loudly if the layout shifts.
        let mut keys: Vec<String> = Vec::new();
        let mut i = 2;
        for _ in 0..3 {
            let (len, hdr) = match resp[i] {
                0x60..=0x77 => ((resp[i] & 0x1f) as usize, 1),
                other => panic!("unexpected CBOR text header {other:#04x} at {i}"),
            };
            let key = String::from_utf8(resp[i + hdr..i + hdr + len].to_vec()).unwrap();
            keys.push(key);
            i += hdr + len;
            // Skip the value. Only the shapes this stub emits are handled.
            match resp[i] {
                0x50 => i += 1 + 16,    // bytes(16)
                0xA0 => i += 1,         // map(0)
                0x81 => i += 1 + 1 + 8, // array(1) of text(8)
                other => panic!("unexpected CBOR value {other:#04x} at {i}"),
            }
        }

        assert_eq!(keys, vec!["aaguid", "options", "versions"]);
    }

    #[test]
    fn unknown_command_fails_closed() {
        let mut p = StubPhone::new();
        // 0x01 is authenticatorMakeCredential; the stub does not implement it.
        assert!(matches!(
            p.transact(1, Protocol::Ctap2, &[0x01]),
            Err(PhoneError::Protocol(_))
        ));
    }

    #[test]
    fn cancel_is_honoured() {
        let mut p = StubPhone::new();
        p.cancel(7);
        assert!(matches!(
            p.transact(7, Protocol::Ctap2, &[CTAP_GET_INFO]),
            Err(PhoneError::Denied)
        ));
    }
}
