//! grunt — the laptop side of the passkey authenticator.
//!
//! Presents a virtual FIDO2 USB HID device via `/dev/uhid` so that
//! `libfido2`, OpenSSH, PAM and the browsers see an ordinary security key.
//! It speaks CTAPHID framing and nothing else: the CTAP2 CBOR is forwarded to
//! `gruntd` on the phone, which holds the keys and the approval UI.
//!
//! Deliberately ignorant, per `ARCHITECTURE.md`: no keys, no CBOR parsing, no
//! policy. It is a wire.

pub mod phone;

/// Generated from `proto/grunt.proto` at build time; see `build.rs`.
///
/// `Frame` and `FrameType` live at this level, with the client and server
/// traits in the generated `grunt_transport_client` / `grunt_transport_server`
/// submodules. Nothing in the crate should hand-roll these types.
pub mod pb {
    tonic::include_proto!("grunt.transport.v1");
}

pub mod grpc_phone;

/// In-process `GruntTransport` server for exercising `GrpcPhone` with no phone,
/// no network and no mTLS.
///
/// Compiled for the crate's own unit tests, and for integration tests under
/// `tests/` when the `test-support` feature is on. It is never linked into the
/// shipped binary: the feature is off by default, and nothing in `main.rs` or
/// the rest of the library references it.
#[cfg(any(test, feature = "test-support"))]
pub mod grpc_test_server;

/// The device identity we register with the kernel.
///
/// These are an interface, not a preference: `udev/90-grunt.rules` matches
/// `KERNELS=="0003:1209:F1D0.*"`, and the browsers and `libfido2` classify the
/// device by these IDs. Changing them silently makes the device invisible.
pub mod identity {
    /// pid.codes, the open-source VID range.
    pub const VENDOR_ID: u16 = 0x1209;
    /// Mirrors the FIDO usage page, so it is easy to spot in a device list.
    pub const PRODUCT_ID: u16 = 0xF1D0;
    /// Device name as it appears in udev metadata.
    pub const NAME: &str = "grunt";
}

pub use identity::{NAME as DEVICE_NAME, PRODUCT_ID, VENDOR_ID};
