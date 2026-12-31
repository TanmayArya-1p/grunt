# grunt transport contract

`grunt.proto` is the only interface between the laptop (`grunt`, Rust) and the
phone (`gruntd`, Kotlin/Android). It is a single bidirectional streaming RPC,
`GruntTransport.Transact`, carrying opaque CTAP2 CBOR inside `Frame` messages.

## Frame model

- One stream per CTAPHID transaction. The laptop sends `INIT`, then one or more
  `MSG` frames holding the CTAP2 CBOR request.
- The phone replies with `MSG` frames holding the CTAP2 CBOR response. It may
  emit `KEEPALIVE` frames every 2s while its approval prompt is open.
- Either side may send `CANCEL`. Responses are capped at 8 KB; the whole
  transaction times out at 30s.
- `transaction_id` is the 8-byte CTAPHID CID, constant for the stream.

## Compiling

Both sides generate code from this one file; do not hand-edit generated output.

### Rust (laptop, `grunt/`)

`grunt/build.rs` runs at build time and compiles this file into the crate. It
uses the `tonic-prost-build` front end (which pulls in `tonic-build` for the
service-code emitter) and writes the generated types into Cargo's `OUT_DIR`.
`grunt/src/lib.rs` pulls them into the crate as `grunt::pb`:

```rust
pub mod pb {
    tonic::include_proto!("grunt.transport.v1");
}
```

Nothing else in the crate should hand-roll `Frame` or `FrameType`; use `pb`.

**`protoc` is not assumed to be installed.** `build.rs` uses the `protoc`
binary shipped by the `protoc-bin-vendored` crate, unless the `PROTOC`
environment variable is already set, in which case that wins:

```rust
if std::env::var_os("PROTOC").is_none() {
    std::env::set_var("PROTOC", protoc_bin_vendored::protoc_bin_path()?);
}
```

So a plain `cargo build` works with no system protobuf toolchain. Vendoring is
the fallback, not the rule: a distro or developer override still takes effect.
`build.rs` also declares `cargo:rerun-if-changed=../proto/grunt.proto` so edits
here trigger a rebuild, and `cargo:rerun-if-env-changed=PROTOC`.

Transport note: the client is **plaintext** for now (`http://`), because mTLS
pinned to the laptop's tailnet node identity is a later step. Enabling TLS means
a feature flag on `tonic` plus an identity to pin; nothing else changes.

### Kotlin (phone, `gruntd/`)

`gruntd` compiles the same `.proto` with its own toolchain: the standard
`com.google.protobuf` Gradle plugin generates message classes from
`src/main/proto/`, and `io.grpc:protoc-gen-grpc-kotlin` generates the service
stubs consumed by `GruntTransportService`. The build copies this directory into
`gruntd/app/src/main/proto/`. Keep the two compilations pointed at the same
file; this directory is the source of truth.

### Running the daemon against a real phone

With no configuration `grunt` uses a local stub (`StubPhone`) that answers only
`authenticatorGetInfo`, so the virtual HID device works with no phone present.
To forward CTAP2 to `gruntd` over gRPC, set `GRUNT_PHONE_ENDPOINT`:

```sh
GRUNT_PHONE_ENDPOINT=http://<tailnet-ip>:<port> ./grunt/target/debug/grunt
```

`grunt` prints which transport it selected at startup:

```
grunt: phone transport: stub (set GRUNT_PHONE_ENDPOINT to use a real phone)
grunt: phone transport: gRPC -> http://<tailnet-ip>:<port>
```

An empty value is treated as unset. A malformed endpoint prints a
`grunt:`-prefixed error to stderr and exits non-zero; it never silently falls
back to the stub. The endpoint is not dialled at startup (`connect_lazy`), so a
phone that is off does not stop the daemon from registering the device.

## Transport security

The channel is mTLS. Node identity comes from the tailnet: each end presents a
certificate derived from its node identity, and the laptop's certificate is
pinned on the phone. Only the pinned laptop certificate is accepted; no other
tailnet node can open a stream. `gruntd` binds its listener to the tailnet
interface, not to all interfaces.

## Timeouts and liveness

30s per transaction, enforced by both peers. The phone emits KEEPALIVE so the
laptop can satisfy the CTAPHID client's own timeout while a human approves. On
expiry or abort, the peer sends CANCEL and closes the stream.
