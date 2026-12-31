//! Verify `authenticatorGetAssertion` against a real phone, checking the
//! signature cryptographically and the `rpIdHash` against the RP id.
//!
//! **This asks for a biometric approval on the phone.**
//!
//! Take the credential id and COSE key from `e2e_register`:
//!
//! ```sh
//! cargo run --example e2e_assert -- http://100.101.179.78:50051 \
//!     webauthn.test <credential-id-hex> <cose-key-hex>
//! ```

#[path = "common/mod.rs"]
mod common;

use common::{cbor_text, connect, status_name, transact, Reader};
use ring::signature::{UnparsedPublicKey, ECDSA_P256_SHA256_ASN1};
use sha2::{Digest, Sha256};

fn main() {
    let mut args = std::env::args().skip(1);
    let endpoint = args
        .next()
        .unwrap_or_else(|| "http://100.101.179.78:50051".to_string());
    let rp_id = args.next().unwrap_or_else(|| "webauthn.test".to_string());
    let credential_id = unhex(&args.next().expect("credential id (hex) from e2e_register"));
    let cose = unhex(&args.next().expect("COSE key (hex) from e2e_register"));

    let client_data_hash = [0x22u8; 32];

    let mut phone = connect(&endpoint);
    println!("GET ASSERTION for {rp_id} against {endpoint}");
    println!("approve the prompt on the phone...\n");

    // authenticatorGetAssertion(0x02): map{1: rpId, 2: clientDataHash, 3: allowList}
    let mut req = vec![0x02, 0xa3];
    req.push(0x01);
    req.extend(cbor_text(&rp_id));
    req.push(0x02);
    req.push(0x58);
    req.push(0x20);
    req.extend(client_data_hash);
    req.push(0x03);
    req.push(0x81);
    req.push(0xa1);
    req.extend(cbor_text("id"));
    req.push(0x58);
    req.push(credential_id.len() as u8);
    req.extend(&credential_id);

    let resp = transact(&mut phone, 0x0000_0003, &req);
    let status = resp[0];
    println!("status: {:#04x} ({})", status, status_name(status));
    assert_eq!(status, 0x00, "getAssertion must succeed");

    // Response: map{1: credential, 2: authData, 3: signature, 4: user}
    let mut r = Reader::new(&resp[1..]);
    let (major, n) = r.head();
    assert_eq!(major, 5, "assertion response must be a map");

    let mut auth_data = Vec::new();
    let mut signature = Vec::new();
    for _ in 0..n {
        let key = r.int();
        match key {
            2 => auth_data = r.bytes(),
            3 => signature = r.bytes(),
            _ => r.skip(),
        }
    }

    let flags = auth_data[32];
    let sign_count =
        u32::from_be_bytes([auth_data[33], auth_data[34], auth_data[35], auth_data[36]]);

    println!("  authData:  {} bytes", auth_data.len());
    println!("  signature: {} bytes", signature.len());
    println!(
        "  flags:     {flags:#04x} (UP={} UV={})",
        flags & 0x01 != 0,
        flags & 0x04 != 0
    );
    println!("  signCount: {sign_count}");

    assert!(flags & 0x01 != 0, "user-present flag must be set");
    assert!(
        !signature.is_empty(),
        "no signature: the key refused to sign, which means the approval did not \
         authorise it (KEY_USER_NOT_AUTHENTICATED)"
    );

    // The RP would check this first: the hash binds the assertion to the origin.
    let expected_hash = Sha256::digest(rp_id.as_bytes());
    assert_eq!(
        &auth_data[..32],
        &expected_hash[..],
        "rpIdHash does not match SHA-256(rpId)"
    );
    println!("  rpIdHash:  matches SHA-256({rp_id})");

    // Now the check that actually matters: does the signature verify?
    let mut cr = Reader::new(&cose);
    let (cm, cn) = cr.head();
    assert_eq!(cm, 5, "COSE key must be a map");
    let mut x = Vec::new();
    let mut y = Vec::new();
    for _ in 0..cn {
        match cr.int() {
            -2 => x = cr.bytes(),
            -3 => y = cr.bytes(),
            _ => cr.skip(),
        }
    }
    assert_eq!(x.len(), 32);
    assert_eq!(y.len(), 32);

    // Uncompressed point, as ring expects.
    let mut point = vec![0x04];
    point.extend_from_slice(&x);
    point.extend_from_slice(&y);

    let mut signed = auth_data.clone();
    signed.extend_from_slice(&client_data_hash);

    let public_key = UnparsedPublicKey::new(&ECDSA_P256_SHA256_ASN1, &point);
    match public_key.verify(&signed, &signature) {
        Ok(()) => {
            println!("\nSIGNATURE VERIFIES against the credential public key");
            println!("  signed: authenticatorData || clientDataHash");
            println!("\nOK: a real WebAuthn assertion, signed in the phone's secure");
            println!("    hardware, gated on one biometric approval.");
        }
        Err(e) => {
            eprintln!("\nSIGNATURE FAILED TO VERIFY: {e:?}");
            std::process::exit(1);
        }
    }
}

fn unhex(s: &str) -> Vec<u8> {
    (0..s.len() / 2)
        .map(|i| u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).expect("hex"))
        .collect()
}
