//! End-to-end verification against a real phone.
//!
//! Drives the real `GrpcPhone` client against a running `gruntd` and checks the
//! result cryptographically, rather than just printing it. A signature that
//! does not verify is worthless however well-formed its CBOR is, so these
//! examples assert rather than assert-by-eyeball.
//!
//! Usage, with `gruntd` running on the phone:
//!
//! ```sh
//! cargo run --example e2e_getinfo  -- http://100.101.179.78:50051
//! cargo run --example e2e_register  -- http://100.101.179.78:50051 webauthn.test
//! ```
//!
//! The register run prints the credential id and COSE public key; pass those to
//! `e2e_assert` to verify a signature against them.

// Each example uses a subset of these helpers.
#![allow(dead_code)]

use grunt::grpc_phone::GrpcPhone;
use grunt::phone::{Phone, Protocol};

/// Minimal CBOR reader for the shapes CTAP2 uses here.
///
/// Deliberately small: it exists to check a known structure, not to be a
/// general CBOR library.
pub struct Reader<'a> {
    b: &'a [u8],
    pub i: usize,
}

impl<'a> Reader<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        Reader { b, i: 0 }
    }

    pub fn u8(&mut self) -> u8 {
        let v = self.b[self.i];
        self.i += 1;
        v
    }

    pub fn take(&mut self, n: usize) -> &'a [u8] {
        let v = &self.b[self.i..self.i + n];
        self.i += n;
        v
    }

    /// Read an initial byte and its argument. Consumes the argument bytes.
    pub fn head(&mut self) -> (u8, u64) {
        let h = self.u8();
        let major = h >> 5;
        let info = h & 0x1f;
        let arg = match info {
            0..=23 => info as u64,
            24 => self.u8() as u64,
            25 => {
                let v = u16::from_be_bytes([self.b[self.i], self.b[self.i + 1]]) as u64;
                self.i += 2;
                v
            }
            _ => panic!("unsupported length form {info}"),
        };
        (major, arg)
    }

    pub fn bytes(&mut self) -> Vec<u8> {
        let (m, n) = self.head();
        assert_eq!(m, 2, "expected a byte string");
        self.take(n as usize).to_vec()
    }

    /// Read a CBOR integer, signed.
    ///
    /// Major type 1 is negative, encoded as `-1 - arg`, so the major type must
    /// be read and not just the argument or the sign is lost. That mistake made
    /// an earlier version of this file report zero-length coordinates.
    pub fn int(&mut self) -> i64 {
        let (m, arg) = self.head();
        match m {
            0 => arg as i64,
            1 => -1 - arg as i64,
            _ => panic!("expected an integer"),
        }
    }

    /// Skip one complete item, including nested containers.
    pub fn skip(&mut self) {
        let (major, arg) = self.head();
        match major {
            0 | 1 => {}
            2 | 3 => self.i += arg as usize,
            4 => {
                for _ in 0..arg {
                    self.skip()
                }
            }
            5 => {
                for _ in 0..arg {
                    self.skip();
                    self.skip()
                }
            }
            _ => panic!("unsupported major type {major}"),
        }
    }
}

/// Encode a CBOR text string.
///
/// Handles the 1-, 2- and 4-byte length forms. The earlier version asserted the
/// string was under 24 bytes, which was fine for rp ids and wrong for the
/// endpoint URLs the examples now pass.
pub fn cbor_text(s: &str) -> Vec<u8> {
    let bytes = s.as_bytes();
    let n = bytes.len();
    let mut out = Vec::with_capacity(n + 5);
    if n < 24 {
        out.push(0x60 | n as u8);
    } else if n <= 0xff {
        out.push(0x78);
        out.push(n as u8);
    } else if n <= 0xffff {
        out.push(0x79);
        out.extend_from_slice(&(n as u16).to_be_bytes());
    } else {
        out.push(0x7a);
        out.extend_from_slice(&(n as u32).to_be_bytes());
    }
    out.extend_from_slice(bytes);
    out
}

/// Connect to a phone, exiting with a clear message on failure.
pub fn connect(endpoint: &str) -> GrpcPhone {
    match GrpcPhone::new(endpoint) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("could not build the client for {endpoint}: {e}");
            std::process::exit(1);
        }
    }
}

/// Run one transaction, exiting with a clear message on a transport failure.
pub fn transact(phone: &mut GrpcPhone, id: u64, req: &[u8]) -> Vec<u8> {
    match phone.transact(id, Protocol::Ctap2, req) {
        Ok(r) => r,
        Err(e) => {
            eprintln!("transport error: {e}");
            eprintln!("(is gruntd running on the phone, and the screen on?)");
            std::process::exit(1);
        }
    }
}

/// Explain a CTAP2 status byte.
pub fn status_name(code: u8) -> &'static str {
    match code {
        0x00 => "success",
        0x01 => "invalid command",
        0x02 => "invalid CBOR",
        0x03 => "invalid length",
        0x12 => "invalid credential",
        0x26 => "unsupported algorithm",
        0x27 => "operation denied",
        0x2B => "unsupported option",
        0x2E => "no credentials",
        0x2F => "user action timeout",
        _ => "unknown status",
    }
}
