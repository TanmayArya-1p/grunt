//! Verify `authenticatorMakeCredential` against a real phone, and print the
//! credential so `e2e_assert` can check a signature against it.
//!
//! **This asks for a biometric approval on the phone.** Nothing is created
//! until the prompt is accepted.
//!
//! ```sh
//! cargo run --example e2e_register -- http://100.101.179.78:50051 webauthn.test
//! ```

#[path = "common/mod.rs"]
mod common;

use common::{cbor_text, connect, status_name, transact, Reader};

fn main() {
    let mut args = std::env::args().skip(1);
    let endpoint = args
        .next()
        .unwrap_or_else(|| "http://100.101.179.78:50051".to_string());
    let rp_id = args.next().unwrap_or_else(|| "webauthn.test".to_string());

    let mut phone = connect(&endpoint);
    println!("MAKE CREDENTIAL for {rp_id} against {endpoint}");
    println!("approve the prompt on the phone...\n");

    // authenticatorMakeCredential(0x01):
    //   map{1: clientDataHash, 2: rp{id,name}, 3: user{id,name,displayName},
    //       4: [ {alg, type} ]}
    let mut req = vec![0x01, 0xa4];
    req.push(0x01);
    req.push(0x58);
    req.push(0x20);
    req.extend(std::iter::repeat(0x11).take(32));

    req.push(0x02);
    req.push(0xa2);
    req.extend(cbor_text("id"));
    req.extend(cbor_text(&rp_id));
    req.extend(cbor_text("name"));
    req.extend(cbor_text("grunt"));

    req.push(0x03);
    req.push(0xa3);
    req.extend(cbor_text("id"));
    req.push(0x44);
    req.extend([1, 2, 3, 4]);
    req.extend(cbor_text("name"));
    req.extend(cbor_text("alice"));
    req.extend(cbor_text("displayName"));
    req.extend(cbor_text("Alice"));

    req.push(0x04);
    req.push(0x81);
    req.push(0xa2);
    req.extend(cbor_text("alg"));
    req.push(0x26); // -7, ES256
    req.extend(cbor_text("type"));
    req.extend(cbor_text("public-key"));

    let resp = transact(&mut phone, 0x0000_0002, &req);
    let status = resp[0];
    println!("status: {:#04x} ({})", status, status_name(status));
    assert_eq!(status, 0x00, "makeCredential must succeed");

    // Attestation object: map{1: fmt, 2: authData, 3: attStmt}
    let mut r = Reader::new(&resp[1..]);
    let (major, n) = r.head();
    assert_eq!(major, 5, "attestation object must be a map");
    assert_eq!(n, 3, "attestation object has three fields");

    let mut fmt = String::new();
    let mut auth_data = Vec::new();
    for _ in 0..n {
        let key = r.int();
        match key {
            1 => {
                let (m, len) = r.head();
                assert_eq!(m, 3);
                fmt = String::from_utf8_lossy(r.take(len as usize)).into();
            }
            2 => auth_data = r.bytes(),
            3 => {
                // Self-attestation: the statement must be present and empty.
                let (m, len) = r.head();
                assert_eq!(m, 5, "attStmt must be a map");
                assert_eq!(len, 0, "self-attestation must carry an empty attStmt");
            }
            other => panic!("unexpected attestation field {other}"),
        }
    }

    println!("  fmt: {fmt}");
    assert_eq!(fmt, "packed");

    // authData: rpIdHash(32) | flags(1) | signCount(4) | attestedCredentialData
    let rp_hash = &auth_data[..32];
    let flags = auth_data[32];
    let sign_count =
        u32::from_be_bytes([auth_data[33], auth_data[34], auth_data[35], auth_data[36]]);
    println!("  rpIdHash:  {}", hex(rp_hash));
    println!("  flags:     {flags:#04x}");
    println!("  signCount: {sign_count}");

    assert!(flags & 0x01 != 0, "user-present flag must be set");
    assert!(
        flags & 0x40 != 0,
        "attested-credential-data flag must be set"
    );
    assert_eq!(
        rp_hash,
        &sha256(rp_id.as_bytes())[..],
        "rpIdHash must be SHA-256 of the rp id"
    );

    let mut ad = Reader::new(&auth_data[37..]);
    let aaguid = ad.take(16).to_vec();
    let id_len = u16::from_be_bytes([ad.u8(), ad.u8()]) as usize;
    let credential_id = ad.take(id_len).to_vec();
    let cose = ad.take(auth_data.len() - 37 - 16 - 2 - id_len).to_vec();

    println!("  aaguid:    {}", hex(&aaguid));
    println!("  credId:    {}", hex(&credential_id));
    println!("  COSE key:  {} bytes", cose.len());

    assert_eq!(
        aaguid,
        vec![0u8; 16],
        "aaguid must be the unset all-zero value"
    );

    // The COSE key must have the five expected labels, and real coordinates.
    let mut cr = Reader::new(&cose);
    let (cm, cn) = cr.head();
    assert_eq!(cm, 5);
    let mut labels = Vec::new();
    let mut x = Vec::new();
    let mut y = Vec::new();
    for _ in 0..cn {
        let label = cr.int();
        labels.push(label);
        match label {
            -2 => x = cr.bytes(),
            -3 => y = cr.bytes(),
            _ => cr.skip(),
        }
    }
    labels.sort();
    // 1=kty, 3=alg, -1=crv, -2=x, -3=y. All five are required for an ES256
    // COSE_Key; an earlier assertion here omitted crv, which was itself a bug.
    assert_eq!(labels, vec![-3, -2, -1, 1, 3], "unexpected COSE labels");
    assert_eq!(x.len(), 32, "x must be 32 bytes");
    assert_eq!(y.len(), 32, "y must be 32 bytes");
    println!("  COSE labels: correct (1, 3, -1, -2, -3)");
    println!("  coordinates: 32 bytes each");

    println!("\nOK: valid attestation object");
    println!("\nto verify an assertion against this credential, run:");
    println!(
        "  cargo run --example e2e_assert -- {endpoint} {rp_id} {} {}",
        hex(&credential_id),
        hex(&cose)
    );
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn sha256(data: &[u8]) -> Vec<u8> {
    use sha2::{Digest, Sha256};
    Sha256::digest(data).to_vec()
}
