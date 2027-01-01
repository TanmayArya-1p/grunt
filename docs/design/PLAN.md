# grunt: CTAP2 authenticator on Android, virtual FIDO device on Linux

Every component is a grunt: the laptop binary is `grunt`, the phone daemon is
`gruntd`, the wire contract is `grunt-proto`. See `INTERFACES.md`.

## What this is

A passkey authenticator that lives on an Android phone's secure element and signs
requests for a Linux laptop over the tailnet. The private key never leaves the
phone. The laptop presents a virtual FIDO2 HID device so tools that already speak
CTAP2 (SSH, PAM, `gpg`, LUKS, Chromium) work with no patching.

## Requirements

R1. Signing happens on trusted hardware: key generated in and never leaves the
    phone's secure hardware. **Note (2026-12-31): the connected phone is a
    OnePlus CPH2717 with NO StrongBox, only a TEE-backed keystore.** See
    `INTERFACES.md`. R1's intent still holds; its wording is now wrong.
R2. Every signature needs an explicit user gesture. Confirmation is per
    assertion, not ambient.
R3. No private key material on the laptop, not even wrapped.
R4. Convenience: it should not feel worse than a YubiKey.

## Non-goals

- Shipping. This is a personal tool, single user, one laptop and one phone.
- macOS and Windows support. Linux only.
- Ambient or sensor-based auto-approval. See "Rejected designs" below.

## Architecture

```
┌──────────────────────────────┐          ┌───────────────────────────────┐
│ LAPTOP (victus, Linux)       │          │ PHONE (Android)               │
│                              │          │                               │
│ ┌──────────────────────────┐ │          │ ┌───────────────────────────┐ │
│ │ ssh / pam_u2f / gpg /    │ │          │ │ gruntd (Kotlin)          │ │
│ │ chromium / systemd-crypt │ │          │ │                           │ │
│ └────────────┬─────────────┘ │          │ │  ┌─────────────────────┐  │ │
│              │ libfido2      │          │ │  │ CTAP2 core          │  │ │
│              │ / udev        │          │ │  │ makeCredential      │  │ │
│ ┌────────────▼─────────────┐ │          │ │  │ getAssertion        │  │ │
│ │ grunt (Rust daemon)      │ │          │ │  └────────┬────────────┘  │ │
│ │                          │ │          │ │           │               │ │
│ │  ┌────────────────────┐  │ │          │ │  ┌────────▼────────────┐  │ │
│ │  │ CTAPHID state      │  │ │          │ │  │ StrongBox keystore  │  │ │
│ │  │ machine            │  │ │          │ │  │ (key never leaves)  │  │ │
│ │  └────────┬───────────┘  │ │          │ │  └─────────────────────┘  │ │
│ │           │ /dev/uhid    │ │          │ │           │               │ │
│ │  ┌────────▼───────────┐  │ │          │ │  ┌────────▼────────────┐  │ │
│ │  │ transport client   │◄─┼─┼──────────┼─┼──┤ transport server    │  │ │
│ │  │ gRPC over mTLS     │  │ │ tailnet  │ │  │ gRPC over mTLS      │  │ │
│ │  └────────────────────┘  │ │          │ │  └────────┬────────────┘  │ │
│ └──────────────────────────┘ │          │ │           │               │ │
│                              │          │ │  ┌────────▼────────────┐  │ │
│                              │          │ │  │ approval UI         │  │ │
│                              │          │ │  │ biometric + origin  │  │ │
│                              │          │ │  └─────────────────────┘  │ │
└──────────────────────────────┘          └───────────────────────────────┘
```

## Components

### 1. `grunt` (laptop, Rust)

One binary, one job: be a FIDO2 USB HID device that does not exist.

- Opens `/dev/uhid` and registers a HID device with usage page `0xF1D0`,
  usage `0x01` (FIDO). The kernel then advertises it to `udev`.
- Runs the CTAPHID state machine: `INIT`, `PING`, `WINK`, `CANCEL`,
  `KEEPALIVE`, `MSG`, `CBOR`. Splits and reassembles 64-byte HID reports and
  packs the CBOR payloads into transport frames.
- Emits `KEEPALIVE` frames while the phone prompt is open, otherwise the HID
  layer times out the transaction during a slow approval.
- Opens one gRPC stream over the tailnet per transaction and forwards the CBOR.
- Does not parse CBOR, does not know about origins, does not hold keys. It is a
  wire, not a policy engine.

### 2. `gruntd` (phone, Kotlin)

The authenticator. Speaks CTAP2 and owns the keys.

- **CTAP2 core:** implements `authenticatorMakeCredential` and
  `authenticatorGetAssertion`, plus `authenticatorGetInfo` and
  `authenticatorClientPIN` (or the platform biometric equivalent).
- **Keystore (TEE-backed on this phone; StrongBox where available):** generates
  P-256 keys with `setUserAuthenticationRequired(true)`. The key is created with
  `setInvalidatedByBiometricEnrollment(true)` so adding a fingerprint wipes it.
  `setIsStrongBoxBacked(true)` is a *preference* to try, not a requirement: the
  connected phone has no StrongBox, so forcing it would make the app fail on its
  only target. See `INTERFACES.md`.
- **Transport server:** gRPC over mTLS on the tailnet. Tailscale's `tsnet` or
  plain `tls.Config` with the tailnet certs; either way, only the laptop's node
  identity can connect.
- **Approval UI:** on each `getAssertion`, show the RP ID and the origin parsed
  from `clientDataJSON`, then require biometric. This is the R2 gate. It is not
  skippable and not cached beyond the window in "Convenience" below.

### 3. Transport

gRPC, one bidirectional stream per CTAPHID transaction, mTLS pinned to the
laptop's tailnet identity.

- Frame: `{ transaction_id, type: INIT|MSG|CANCEL|KEEPALIVE, payload: bytes }`.
- Message size is small (CTAP2 requests are well under 1 KB, responses up to
  8 KB for large credential lists). No streaming or chunking needed at the
  transport layer; CTAPHID already chunks at 64 bytes.
- Timeout: 30 s per transaction, with `KEEPALIVE` every 2 s.

### 4. Convenience layer (on the phone)

In order of build priority:

1. **Lockscreen notification with actions.** Assertion arrives as a
   notification, "Approve / Deny", tap expands to the biometric dialog. The
   tap is an explicit gesture.
2. **Fixed N-minute cache, N = 15.** After one biometric approval, later
   assertions for the same RP within the window skip the fingerprint but still
   show the origin. Wall-clock expiry, no conditions. Per-RP scope.
3. **Flip-to-approve.** Accelerometer double-tap while the prompt is up, for
   when the phone is already in hand.
4. **Wear OS** if a watch is available. Prompt on wrist, tap to sign.

Nothing here changes *whether* an assertion is approved per request, only how
cheap the approval is.

## Rejected designs

**Pocket detection as an approval signal.** An earlier version extended the
auth window while the phone was in a pocket. This fails because the phone is in
a pocket for most of the day, so expiry becomes attacker-controlled (just wait)
rather than clock-controlled. An attacker with the laptop gets silent signatures
for as long as the phone stays pocketed. It removes R2 by construction. Do not
reintroduce this in any form, including "slightly extended" or "small
increment". The defect is the shape of the rule (conditional expiry), not its
size.

The same objection kills geofencing, time-of-day rules, and Bluetooth proximity
to the laptop: any input an attacker can keep supplying for free is not a
gesture.

## Build order

1. `grunt` skeleton: open `/dev/uhid`, register a FIDO HID device, verify
   `fido2-token -L` (or `libfido2` example `lsusb`-style probe) sees it.
2. CTAPHID state machine: `INIT`/`PING` against the virtual device with no
   phone attached. Return a canned `getInfo`.
3. Transport: gRPC echo between laptop and phone, mTLS, one frame per message.
4. Phone CTAP2 `getInfo` response, forwarded through the daemon. Confirm
   `fido2-token -I` reads it.
5. StrongBox key generation, `makeCredential` for a test RP.
6. `getAssertion` with the biometric gate. Confirm the assertion verifies
   server-side.
7. Wire up SSH (`sk-ssh-ed25519`) as the first real consumer.
8. Convenience layer: notification, then cache, then flip, then Wear.

## Environment notes (probed 2026-12-31)

- Kernel `7.0.0-56-generic`, `/dev/uhid` present, mode `crw------- root root`.
  Needs a udev rule to grant the daemon access, or run the daemon with the
  right group. **Correction (2026-12-31): `modprobe uhid` IS needed.** The
  module is loadable and was not loaded; the `/dev/uhid` node was stale and
  `/sys/class/misc/uhid` did not exist. See `SESSION-STATE.md`.
- Rust 1.97.0-nightly, cargo present.
- `libfido2.so.1` 1.16.0 installed (runtime only, no `-dev` package and no
  `fido2-token` binary; install `libfido2-dev` and `fido2-tools` for testing).
- Browsers: `google-chrome-stable` and `firefox` present, no Chromium package.
- Tailscale: confirm the phone and laptop are both on the tailnet before step 3.
