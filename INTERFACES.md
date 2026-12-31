# grunt — frozen interfaces

Decisions here are settled. Sub-agents build against them; change them only in
this file first, then propagate.

## Naming (the "grunt" scheme)

Every component is a grunt. The phone daemon is `gruntd`.

| Component | Language | Where | Role |
| --- | --- | --- | --- |
| `grunt` | Rust | laptop | virtual FIDO2 HID device + CTAPHID framing + gRPC client |
| `gruntd` | Kotlin | phone | CTAP2 core, StrongBox keys, approval UI, gRPC server |
| `grunt-proto` | protobuf | shared | the wire contract, compiled both sides |
| `90-grunt.rules` | udev | laptop | grants `/dev/uhid` and the generated hidraw node |

Old names, now retired: `virt-fido` (the laptop binary), `passkeyd` (the phone
daemon), `phone-passkey` (the directory, kept only because moves break tooling).

## Wire contract

One bidirectional gRPC stream per CTAPHID transaction. Defined in
`proto/grunt.proto` — **that file is the source of truth**; the sketch below is
for orientation only.

```proto
message Frame {
  bytes transaction_id = 1;  // 8-byte CTAPHID channel id, big-endian
  FrameType type = 2;
  bytes payload = 3;         // CTAP2 CBOR; opaque to the transport
}
enum FrameType {
  FRAME_TYPE_UNSPECIFIED = 0;  // never sent; 0 is reserved
  FRAME_TYPE_INIT = 1;
  FRAME_TYPE_MSG = 2;
  FRAME_TYPE_CANCEL = 3;
  FRAME_TYPE_KEEPALIVE = 4;
}
service GruntTransport { rpc Transact(stream Frame) returns (stream Frame); }
```

- 30 s timeout per transaction, `KEEPALIVE` every 2 s while the phone prompt is
  open.
- Response payloads up to 8 KB (large credential lists).
- mTLS, pinned to the laptop's tailnet node identity.

### Transaction sequence (frozen)

```
laptop -> phone:  INIT                       (once, opens the transaction)
laptop -> phone:  MSG(payload)               (one or more; concatenated = request CBOR)
phone  -> laptop: KEEPALIVE                  (zero or more, ~2 s apart)
phone  -> laptop: MSG(payload)               (one or more; concatenated = response CBOR)
either direction: CANCEL                     (abort; receiver tears down)
```

A peer that receives a non-`MSG` frame mid-payload must treat it as a protocol
error. `transaction_id` is constant for the life of the stream.

## The gRPC transport build (step 3) — interfaces FROZEN 2026-12-31

Three pieces, three owners. Do not cross the seams.

### A. Code generation (`grunt/build.rs`)

`proto/grunt.proto` is compiled with `tonic-prost-build` into a module the crate
includes as `grunt::pb`.

**The real generated paths, verified against tonic 0.14 output** (the first
draft of this section guessed wrong, so do not copy the sketch):

```rust
pub mod pb {
    // message + enum live at the top level
    pub struct Frame { pub transaction_id: Vec<u8>, pub r#type: i32, pub payload: Vec<u8> }
    pub enum FrameType { Unspecified = 0, Init = 1, Msg = 2, Cancel = 3, Keepalive = 4 }
    pub mod grunt_transport_client { pub struct GruntTransportClient<T>; }
    pub mod grunt_transport_server { pub trait GruntTransport; pub struct GruntTransportServer<T>; }
}
```

Two things that bit us and will bite again:

- **`tonic_build::configure()` does not exist in 0.14.** The codegen entry point
  is `tonic_prost_build::configure()`; `tonic-build` alone is not enough.
- **`tonic-prost` must be a direct dependency**, because the generated code
  names `tonic_prost::ProstCodec`.
- The RPC method is `transact` (snake_cased), not `Transact`.

`PROTOC` is not assumed installed; `build.rs` uses `protoc-bin-vendored`'s
binary unless the env var is already set.

### B. `GrpcPhone` (`grunt/src/grpc_phone.rs`) — implements `Phone`

```rust
impl Phone for GrpcPhone {
    fn transact(&mut self, transaction_id: u64, cbor: &[u8]) -> Result<Vec<u8>, PhoneError>;
    fn cancel(&mut self, transaction_id: u64);
}
```

Rules, all of which the tests pin:

1. Opens **one stream per `transact` call**; sends `INIT` then one `MSG` with
   the whole request (grunt never splits: CTAPHID already chunked it).
2. Concatenates `MSG` payloads until the phone's stream half-closes; returns
   them as the response. Ignores `KEEPALIVE` frames but counts them.
3. A `CANCEL` from the phone, or any gRPC error, maps to `PhoneError::Denied`
   (user denied) or `PhoneError::Unreachable` (transport), never a panic.
4. `transact` blocks the caller (the CTAPHID loop is synchronous) but must not
   block the tokio runtime: it owns a current-thread runtime internally.
5. `transact` past 30 s returns `PhoneError::Timeout`.
6. `cancel(id)` causes the next/current `transact` for that id to return
   `PhoneError::Denied` and closes the stream.

`GrpcPhone` is constructed from an endpoint string:
`GrpcPhone::new(endpoint: &str) -> Result<Self, PhoneError>`.

### C. Test double server (`grunt/src/grpc_test_server.rs`, `#[cfg(test)]`)

An in-process `GruntTransport` server so `GrpcPhone` is testable with **no
phone, no network, no mTLS**. It must let a test script the phone side:
`TestServer::start(handler)` returns the endpoint string plus a handle to
inject responses and to assert on frames received. This is what makes the whole
thing green without hardware.

### D. The Kotlin side (`gruntd/`)

`gruntd/.../GruntTransportService.kt` mirrors the same contract. It is
**not compiled** — this machine has no Android SDK and no Kotlin compiler, so
it is verified by inspection only, and it must stay that way until a phone or
CI with the Android toolchain exists.

Two things it pins that the Rust side must agree with:

- `FrameType` **has an `UNSPECIFIED = 0` member**, matching proto3. Rust
  generated enums will also have 0 as a variant; neither side may send it.
- Frame-assembly rules: request opens with `INIT`, `MSG` payloads concatenate,
  `KEEPALIVE` carries no data, `CANCEL` aborts. Caps: request and response
  8 KB, gRPC message 4 KB, keepalive 2 s, transaction 30 s.

Do not "simplify" the Kotlin by dropping `UNSPECIFIED` or the bounds checks; the
generated code will not line up otherwise.

### Main loop change (`grunt/src/main.rs`)

`StubPhone` stays the default so the device still works with no phone. Selecting
`GrpcPhone` is via env var `GRUNT_PHONE_ENDPOINT`; when set, `main` builds a
`GrpcPhone` instead. Unset = current behaviour, byte for byte.

## The phone app (`gruntd/`) — interfaces FROZEN 2026-12-31

**Decision: the CTAP2 state machine is Kotlin, on the phone.** Open since the
first session; settled now. Keystore/StrongBox is a Kotlin API, JNI bindings to
it are tedious and fragile, and the phone is where the policy belongs anyway.
The laptop stays a dumb wire, as `ARCHITECTURE.md` argues.

### The seam, and why the old sketch was wrong

The transport delivers **one opaque CTAP2 CBOR blob** per transaction and
expects one back. `clientDataHash` and the RP id are *inside* that blob; the
laptop never parses them. The existing `Ctap2Core` sketch took
`(request, clientDataHash)` separately, which the transport cannot supply.

Frozen interface:

```kotlin
/** One CTAP2 request in, one CTAP2 response out. Both are CTAP 2.1 CBOR. */
fun interface Ctap2Command {
    fun handle(request: ByteArray): ByteArray
}

class Ctap2Core(
    private val approvalGate: ApprovalGate,
    private val keys: StrongBoxKeys,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Dispatches on the CTAP2 command byte. Unknown commands fail closed. */
    fun handle(request: ByteArray): ByteArray
}
```

Rules that bind every implementation:

1. `handle` never throws for a malformed request; it returns a CTAP2 error
   response (`0x01` invalid command, `0x02` invalid CBOR, `0x03` invalid
   length, `0x12` invalid credential, `0x2B` unsupported option).
2. Anything that can produce a signature goes through `ApprovalGate.approve`
   first. Nothing auto-approves. A denied prompt returns CTAP2 error `0x27`
   (`OPERATION_DENIED`).
3. The RP id shown to the user comes from the parsed request, never from
   something the laptop supplies out of band.
4. `getInfo` reports only capabilities actually enforced. No `clientPin` unless
   PIN is implemented; no `uv` unless biometric is wired.
5. Errors carry no key material, no PIN, and no user identifiers in their text.

### Files and ownership

| File | Role |
| --- | --- |
| `Ctap2Core.kt` | command dispatch + the four commands |
| `Ctap2Messages.kt` | request parsing, response encoding |
| `AuthenticatorData.kt` | the signed structure |
| `Cbor.kt` | minimal canonical CBOR read/write, CTAP2 rules |
| `CredentialStore.kt` | credential model + atomic file writes |
| `CredentialCodec.kt` | the credential file format |
| `PayloadCipher.kt` | AES-256-GCM sealing |
| `EncryptedFileCredentialStore.kt` | the store |
| `CredentialKeys.kt` | key interface + aliases |
| `StrongBoxKeys.kt` | KeyStore access, key generation, signing |
| `ApprovalGate.kt` | the biometric choke point (interface only) |
| `GruntTransportService.kt` | gRPC framing + the binding |
| `MainActivity.kt` | launches the server, shows status |

**Canonical CBOR is not optional.** The `getInfo` ordering bug on the Rust side
was found by Chrome and cost real time. Kotlin must emit the same canonical
ordering: map keys sorted by encoded length, then byte-wise lexically.

## The gRPC binding — FROZEN 2027-01-01

The generated types are at `dev.grunt.gruntd.transport`:
`Frame`, `FrameType`, `GruntTransportGrpc`, `GruntTransportGrpcKt`.
The local `Frame`/`FrameType` mirrors in `GruntTransportService.kt` are
**deleted**; the generated types are used directly.

### A. The service (`GruntTransportService.kt`)

Extends the generated coroutine base class:

```kotlin
class GruntTransportService(
    private val core: Ctap2Core,
    private val keepaliveIntervalMs: Long = 2_000L,
) : GruntTransportGrpcKt.GruntTransportCoroutineImplBase() {

    override fun transact(requests: Flow<Frame>): Flow<Frame> = flow { ... }
}
```

Rules, all of which the tests pin:

1. Read the inbound flow. The **first frame must be `INIT`**; anything else is a
   protocol error and the stream closes with `INVALID_ARGUMENT`.
2. Concatenate `MSG` payloads into the CTAP2 request. Stop at the first
   non-`MSG` frame.
3. **Emit `KEEPALIVE` every `keepaliveIntervalMs`** while `core.handle` is
   running, so the laptop's CTAPHID client does not time out during a slow
   approval. This is the whole reason the frame type exists.
4. A `CANCEL` from the laptop aborts the transaction and no response is sent.
5. Dispatch via `core.handle(request)`, then emit the response as one `MSG`
   frame (grunt never splits; CTAPHID chunks at 64 bytes, not here).
6. Cap the request at 8 KB and the response at 8 KB. Over either limit is a
   `RESOURCE_EXHAUSTED` status, not a truncation.
7. **Never throw out of the flow.** A gRPC error status is the only way the
   laptop learns something went wrong; an exception escaping the flow is a
   transport-level failure the laptop cannot interpret.

`Ctap2Core.handle` already returns CTAP2 error statuses rather than throwing, so
the service's job is framing and keepalives, not error mapping.

### B. Real attestation (`CredentialKeys.publicKey`)

`makeCredential` cannot build attested credential data without the public key,
and the interface deliberately exposes no key material. Add exactly:

```kotlin
/**
 * The P-256 public key for a credential, as a COSE_Key.
 * No private material is exposed.
 * @throws NoSecureHardwareException if no key exists under [alias].
 */
fun publicKey(alias: String): CoseKey
```

where

```kotlin
/** COSE_Key for ES256, per RFC 9052 §7. */
data class CoseKey(val x: ByteArray, val y: ByteArray) {
    /** Canonical CBOR: {1: 2, 3: -7, -1: 1, -2: x, -3: y}. */
    fun encode(): ByteArray
}
```

COSE field numbers are fixed and must not be guessed: `1` = kty, `3` = alg,
`-1` = crv, `-2` = x, `-3` = y. For ES256: kty `2` (EC2), alg `-7`, crv `1`
(P-256). `x` and `y` are 32-byte big-endian, left-padded if shorter.

`StrongBoxKeys` implements it by reading the key's public key out of the
`KeyStore` entry. **A missing key throws**; it never returns zeros, because an
all-zero public key would produce an attestation that verifies as garbage
rather than failing.

### C. Launch (`MainActivity.kt`)

`MainActivity` starts the gRPC server on app launch, bound to the tailnet
address, and shows the bound address and a credential count. It is the only
place that knows about Android lifecycle; everything else stays testable.

Binding to `0.0.0.0` is acceptable for now because mTLS is not yet in place and
the tailnet interface is the only reachable path. **This must become
tailnet-only once mTLS lands**, and is noted in the code.

### Credential storage — DECIDED 2026-12-31: encrypted file

Not Room, not SQLCipher. One encrypted file, because the dataset is tiny (a
personal tool: tens of credentials at most), the access pattern is
lookup-by-RP rather than queries, and a single file is far easier to reason
about, back up and wipe than a database.

**File:** `filesDir/credentials.bin` (app-private storage).

**Format:**

```
offset  size  field
0       4     magic "GRNT"
4       1     format version (1)
5       1     KDF identifier (1 = none; the DEK comes from the Keystore)
6       1     cipher identifier (1 = AES-256-GCM)
7       1     reserved, zero
8       12    GCM nonce, random per write
20      4     ciphertext length, big-endian
24      N     ciphertext
24+N    16    GCM tag
```

The plaintext is canonical CBOR: a map `{"credentials": [...]}`.

**Key management — the part that matters.** The file is encrypted with a
256-bit Data Encryption Key that is **itself a Keystore key**, created with
`setUserAuthenticationRequired(false)`. That is deliberate and needs stating:

- The DEK must be readable *without* a biometric prompt, or the app could not
  list credentials without asking for a fingerprint first. The per-assertion
  gate is on the *signing* key, not on the DEK.
- The DEK never leaves the Keystore; encryption and decryption happen through
  `Cipher` with the Keystore-backed key.
- AAD is the file header, so a header edit fails the tag rather than silently
  reinterpreting the file.

This means an attacker with the file but not the device gets nothing, and an
attacker with the device gets nothing without the app's Keystore entry. What it
does **not** protect against is code execution inside the app's own process on
an unlocked, rooted device. That is the same bound as the TEE and should not be
overstated.

**Atomicity:** write to `credentials.bin.tmp`, `fsync`, then `rename`. A crash
mid-write leaves the previous file intact. A `flock`-style lock is unnecessary
on Android, where the app is the only writer.

**What is stored per credential:** credential id, RP id, user handle, the
Keystore alias of the signing key, and the signature counter. No private key
material is ever in this file — the signing keys stay in the Keystore and the
file holds only a reference to them.

**Failure behaviour:** a file that fails to decrypt is reported and left alone,
never silently truncated or recreated, so a bug cannot quietly destroy
credentials. `authenticatorReset` is the only path that deletes it.

### Build

Needs a toolchain that is not on this machine: Android SDK, Gradle, JDK 17 or
21 (JDK 25 is too new for current Android Gradle Plugin). Once present:
`./gradlew :app:assembleDebug`, then `adb install -r`.

## DEVICE REALITY CHECK: this phone has NO StrongBox (2026-12-31)

Probed the connected phone (`OnePlus CPH2717`, Android 16 / SDK 36, arm64-v8a)
over adb. **There is no discrete secure element.**

Evidence, three independent checks that agree:

```
$ adb shell pm list features | grep -i strongbox
(android.hardware.strongbox_keystore is ABSENT)
  present instead: android.hardware.hardware_keystore=300
                   android.hardware.keystore.app_attest_key

$ adb shell service list | grep IKeyMintDevice     # 2 = TEE + StrongBox; 1 = TEE only
82  android.hardware.security.keymint.IKeyMintDevice/default: []

$ adb shell ls /vendor/bin/hw/ | grep -i keymint
android.hardware.security.keymint@3.0-service.trustonic
```

A StrongBox device exposes a **second** `IKeyMintDevice/strongbox` instance.
This one has only the default (TEE), and the vendor HAL is Trustonic, a TEE
vendor. `remote_provisioning.strongbox.rkp_only` is set but inert without the
hardware.

### What this means

- **R1 as written cannot hold.** The plan says keys live in "the phone's
  StrongBox / TEE", but every mention of StrongBox in `PLAN.md` and
  `ARCHITECTURE.md` assumed the discrete chip. `setIsStrongBoxBacked(true)`
  will throw `StrongBoxUnavailableException` on this device.
- **The TEE fallback is not a fallback here — it is the only option.** TEE keys
  are still non-exportable and hardware-backed, which satisfies R1's *intent*
  ("the private key never leaves the phone"), but at a lower security level than
  the plan claims. TEE-resident keys are exposed to a compromised TEE/TrustZone,
  whereas StrongBox is not.
- **The ~16-key ceiling worry is moot.** It was a StrongBox limitation. TEE
  keystore key limits are far higher, so the whole HKDF-master-key workaround
  (asked about four times across sessions) **is not needed**. That open question
  can be closed.
- **Attestation is weaker.** Without StrongBox, attestation certificates are
  TEE-signed, not SE-signed. Some RPs inspect the attestation chain; for a
  personal tool with `attestation: none` (what the probe page uses) this does
  not matter.

### Decision required

This is the user's call, not the agent's. The options are:

1. **Accept TEE backing.** Change `setIsStrongBoxBacked(true)` to try StrongBox
   and fall back to TEE, or set it `false` outright. Update R1's wording from
   "StrongBox" to "hardware-backed keystore (TEE)". The device works; the
   security claim is weaker. **This is the pragmatic path and what the code
   should do by default.**
2. **Get a StrongBox phone.** Several Pixel and Samsung flagship models have it.
   Nothing else in the design changes.
3. **Stop.** If StrongBox specifically is a requirement, this hardware cannot
   meet it and no amount of code will change that.

Until this is settled, `StrongBoxKeys.kt` must **not** hardcode
`setIsStrongBoxBacked(true)`, or the app will simply fail on the one phone it
is being built for.

## The CTAPHID INIT caps byte — pinned 2027-01-01

One bit in one response decides which protocol every client uses.

```
CTAPHID INIT response, 17 payload bytes:
  [0..8]   nonce, echoed
  [8..12]  the allocated channel id
  [12]     protocol version (2)
  [13..16] device version
  [16]     capabilities  <-- bit 0x04 selects CTAP2
```

`libfido2` reads this response into a `fido_ctap_info_t`, and
`fido_dev_is_fido2()` is `attr.flags & FIDO_CAP_CBOR` where `FIDO_CAP_CBOR` is
`0x04` (`src/fido/param.h:101`). **If that bit is clear, libfido2 uses CTAP1/U2F
instead**, which grunt does not implement.

That matters for `sudo`: `pam_u2f` is a thin wrapper over libfido2, so it
inherits the choice. With the bit set it uses CTAP2, which works. With the bit
clear it falls back to U2F and fails.

**The byte is produced inside `soft-fido2-transport`, not by us.** So it is
pinned by `grunt/tests/ctaphid_contract.rs`, which drives the real handler and
asserts CBOR is advertised. That test was mutation-checked: flipping the byte in
the crate makes it fail with an explanation. A crate upgrade that changes the
byte will fail the build rather than breaking `sudo` silently.

Do not "simplify" that test away. It is the only thing standing between a
working `sudo` and a failure that blames the hardware.

## Device identity — DECIDED, and it is a conflict we must hold the line on

`grunt` presents vendor `0x1209` (pid.codes, the open-source VID range) and
product `0xF1D0` (mirrors the FIDO usage page). This is what a real FIDO key
looks like to `libfido2`, `udev`, and the browsers.

**`soft-fido2-transport` defaults to `0x15d9` / `0x0a37` instead.** Its
`UhidDevice::create_fido_device()` hardcodes those, and its comment says
"NOT Yubico - browsers recognize Yubico and force U2F". We do not want its
defaults. If we adopt the crate we must call
`create_fido_device_with_ids(Some("grunt"), Some(0x1209), Some(0xF1D0), None)`.

Consequence: the udev rule matches `KERNELS=="0003:1209:F1D0.*"`. If the
daemon ever registers with different IDs, the rule silently stops matching and
the browser sees nothing. The IDs are an interface, not a preference.

### Known defects in `soft-fido2-transport`'s uhid module

Read on 2026-12-31, v0.22.3. None of these are fatal; all are reasons to pin a
version and re-check on upgrade.

1. **Event-type constants are wrong.** `linux/uhid.h` is 0-indexed, so
   `UHID_START=2, UHID_STOP=3, UHID_OPEN=4, UHID_CLOSE=5`. The crate has
   `UHID_OPEN=2, UHID_START=4, UHID_STOP=5`. It works only because
   `wait_for_start()` accepts either 2 or 4. A `UHID_CLOSE` (5) would be read
   as its `UHID_STOP`.
2. **Writes the whole 4 KB struct every packet.** `write_packet` sends
   `size_of::<UhidInput2>()` (4102 bytes) rather than the shorter input2 event.
   Correct, wasteful.
3. **Non-blocking polling loop.** `wait_for_start` spins 50 × 100 ms rather
   than blocking on `read()`.

Point 1 is the one to file upstream.

## The central risk: RESOLVED

**Chrome does enumerate `uhid` devices for WebAuthn on Linux.** Verified
2026-12-31 against Chromium `services/device/hid/hid_service_linux.cc`:

- Chrome watches the `hidraw` subsystem through libudev, reads `HID_ID` from
  the parent HID device (`bus:vendor:product`, e.g. `0003:1209:F1D0`), and
  reads the report descriptor from sysfs. It does **not** filter on the
  transport being physical USB.
- A `uhid` device appears as a normal `/dev/hidrawN`, so Chrome sees it.

Corroboration: `madeye/swpasskey` passes the full `libfido2` gate on real
`/dev/uhid` on Linux, and its author states plainly that Chrome uses its own HID
enumeration and does not filter on transport. The one gap in that project is
*Chrome on a Linux desktop* was never run because their test VM was headless.
We have a desktop, so we can close it.

The original worry came from a real bug, but it was a **snap/AppArmor
confinement** bug: a confined browser is denied the `/run/udev/data/+hid:*`
read and then "finds nothing". A stock `google-chrome-stable` from the Ubuntu
archive is not snap-confined and is unaffected.

### Therefore the udev rule must be right

`ATTRS{idVendor}` **never matches a `uhid` device** — `uhid` devices live under
`/sys/devices/virtual/`, they are not USB devices, so the USB attribute walk
finds nothing. This was a latent bug in the original rule. The match is on the
kernel name:

```
KERNEL=="uhid",                        GROUP="uhid", MODE="0660"
KERNELS=="0003:1209:F1D0.*", SUBSYSTEM=="hidraw", GROUP="uhid", MODE="0660"
```

## Library decision

Adopt `soft-fido2` (v0.22.3, AGPL-3.0) for the CTAP2 core and
`soft-fido2-transport` for CTAPHID framing, replacing the hand-rolled
`grunt/src/{uhid,hid}.rs`. Actively maintained (release 6 days before this
note, ~16 k downloads).

What the crates do **not** provide, and what makes grunt grunt:

- The authenticator logic running on a **different machine** over the tailnet.
- Keys in **StrongBox** on that other machine.
- The per-assertion approval gate.

So `grunt` becomes: `soft-fido2-transport`'s UHID device + CTAPHID framing, with
the CTAP2 command handler swapped from `soft-fido2`'s in-process authenticator
to a gRPC client that forwards CBOR to `gruntd`.

## Licence note

`soft-fido2` is **AGPL-3.0**. grunt is a personal, single-user tool that is
never distributed, so the network-copyleft obligation is not triggered. If this
ever ships to another person, revisit.
