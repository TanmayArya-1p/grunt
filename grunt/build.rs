//! Compiles `proto/grunt.proto` into the `grunt::pb` module.
//!
//! The generated code lands in `OUT_DIR` and `src/lib.rs` pulls it in with
//! `tonic::include_proto!("grunt.transport.v1")`.
//!
//! `PROTOC` is not assumed to exist on a build machine, so unless the
//! environment already sets it we point `protoc` at the binary shipped by
//! `protoc-bin-vendored`. Rebuilding a `protoc` is a bigger dependency than
//! compiling a `.proto`, and a missing compiler is a confusing failure mode.
//!
//! This is the only consumer of the `.proto` on the Rust side; `gruntd`
//! compiles the same file with its own toolchain. Keep the two in sync.

use std::path::PathBuf;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    // The workspace-level proto lives one directory up, not inside the crate;
    // that keeps it shared with gruntd rather than duplicated per language.
    let proto_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .ok_or("grunt/build.rs has no parent directory; cannot find proto/")?
        .join("proto");
    let proto = proto_dir.join("grunt.proto");

    if !proto.exists() {
        return Err(format!("proto file not found at {}", proto.display()).into());
    }

    // Only set PROTOC if the caller has not: a distro or a developer override
    // wins, and vendoring is the fallback rather than the rule.
    if std::env::var_os("PROTOC").is_none() {
        std::env::set_var("PROTOC", protoc_bin_vendored::protoc_bin_path()?);
    }

    // Cargo does not watch files outside the crate directory on its own.
    println!("cargo:rerun-if-changed=../proto/grunt.proto");
    println!("cargo:rerun-if-env-changed=PROTOC");

    tonic_prost_build::configure()
        .build_client(true)
        // The test-double server (another agent's file) implements the server
        // trait, so generate both halves here and let the crate decide.
        .build_server(true)
        .compile_protos(&[proto], &[proto_dir])?;

    Ok(())
}
