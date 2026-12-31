//! Verify `authenticatorGetInfo` against a real phone.
//!
//! The simplest end-to-end check: it proves the gRPC path, the CTAP2 dispatch
//! and canonical CBOR encoding all work, with no approval prompt involved.
//!
//! ```sh
//! cargo run --example e2e_getinfo -- http://100.101.179.78:50051
//! ```

#[path = "common/mod.rs"]
mod common;

use common::{connect, status_name, transact, Reader};

fn main() {
    let endpoint = std::env::args()
        .nth(1)
        .unwrap_or_else(|| "http://100.101.179.78:50051".to_string());

    let mut phone = connect(&endpoint);
    println!("GET INFO against {endpoint}");

    let resp = transact(&mut phone, 0x0000_0001, &[0x04]);

    let status = resp[0];
    println!("  status: {:#04x} ({})", status, status_name(status));
    assert_eq!(status, 0x00, "getInfo must succeed");

    let mut r = Reader::new(&resp[1..]);
    let (major, n) = r.head();
    assert_eq!(major, 5, "getInfo response must be a CBOR map");
    println!("  response map: {n} entries");

    // Walk the map and collect the keys, then confirm canonical ordering.
    let mut keys: Vec<Vec<u8>> = Vec::new();
    for _ in 0..n {
        let (kmajor, klen) = r.head();
        assert_eq!(kmajor, 3, "getInfo keys are text");
        keys.push(r.take(klen as usize).to_vec());
        r.skip();
    }
    let names: Vec<String> = keys
        .iter()
        .map(|k| String::from_utf8_lossy(k).to_string())
        .collect();
    println!("  keys, in wire order: {names:?}");

    let mut sorted = keys.clone();
    sorted.sort_by(|a, b| a.len().cmp(&b.len()).then_with(|| a.cmp(b)));
    assert_eq!(
        sorted, keys,
        "getInfo map is not canonical; Chrome would reject it"
    );
    println!("  canonical ordering: OK");

    assert_eq!(r.i, resp.len() - 1, "trailing bytes after the map");
    println!("\nOK: getInfo round trip over the tailnet");
}
