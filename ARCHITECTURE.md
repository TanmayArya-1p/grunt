# Architecture: grunt

Companion to `docs/design/PLAN.md`. This file describes what each component does and how
data moves between them, without prescribing implementation.

## The one-sentence model

The laptop is a dumb wire that presents a fake USB security key; the phone is a
real authenticator that holds the key and asks you to approve each signature.

## Data flow for one SSH login

```
1. User runs: ssh -o IdentityFile=~/.ssh/id_sk host
2. OpenSSH calls libfido2 for a getAssertion.
3. libfido2 enumerates udev, finds the grunt HID device, writes a CBOR
   request into /dev/uhid as CTAPHID MSG packets.
4. grunt reads the HID reports, reassembles the CBOR, opens a gRPC stream
   to the phone, sends { type: MSG, payload: cbor }.
5. gruntd parses the CBOR, extracts the RP ID and clientDataJSON origin.
6. gruntd shows an approval notification with the origin, requires biometric.
   Meanwhile grunt emits CTAPHID KEEPALIVE every 2 s so OpenSSH does not
   time out.
7. On approval, gruntd asks StrongBox to sign the authenticatorData ||
   clientDataHash with the RP's credential key. The private key never leaves
   the secure element.
8. gruntd returns the assertion over gRPC.
9. grunt packs it into CTAPHID MSG packets back through /dev/uhid.
10. libfido2 completes the assertion, OpenSSH verifies and logs in.
```

## Component responsibilities

### grunt (laptop)

| Does | Does not |
| --- | --- |
| Register a virtual FIDO HID device via `/dev/uhid` | Parse CBOR |
| Implement the CTAPHID framing state machine | Know about origins or RP IDs |
| Relay CBOR payloads over gRPC | Hold or touch any key |
| Emit KEEPALIVE during phone-side approval | Enforce any policy |
| Handle CANCEL when the client aborts | Decide whether a request is allowed |

The daemon is deliberately ignorant. Every policy decision lives on the phone,
because the phone is the only component with a secure element and a screen.

### gruntd (phone)

| Does | Does not |
| --- | --- |
| Speak CTAP2 (`getInfo`, `makeCredential`, `getAssertion`, `clientPIN`) | Speak CTAPHID (the laptop handles that) |
| Generate and hold keys in StrongBox | Expose raw key bytes to anyone, ever |
| Show the origin and require biometric per assertion | Auto-approve on ambient signals |
| Enforce the N-minute per-RP cache | Extend the cache on presence or location |

### Transport

| Property | Value |
| --- | --- |
| Protocol | gRPC, bidirectional stream per CTAPHID transaction |
| Security | mTLS, pinned to the laptop's tailnet identity |
| Frame | `{ transaction_id, type, payload }` |
| Timeout | 30 s per transaction |
| Keepalive | laptop sends CTAPHID KEEPALIVE every 2 s while the prompt is open |

## Why this is clean

- **The HID layer is the seam.** Everything above `grunt` (OpenSSH, PAM,
  Chromium) sees a normal USB security key and needs no changes. Everything
  below is your code.
- **Policy lives in one place.** Only the phone decides whether to sign. The
  laptop cannot be tricked into signing anything, because it has no keys and no
  policy.
- **R1 and R2 are structurally enforced.** R1 holds because StrongBox keys are
  non-exportable. R2 holds because the assertion is gated behind a biometric
  dialog triggered by a phone-side UI the laptop cannot reach.
- **No vendor gatekeeping on Linux.** `uhid` is a supported kernel interface,
  not a patched library. There is no fork of `libfido2` to maintain.

## Threat model

| Threat | Result |
| --- | --- |
| Malware reads key from laptop disk | Cannot, no key on laptop |
| Malware scrapes key from laptop RAM | Cannot, no key ever on laptop |
| Malware on laptop requests signatures | Blocked by the phone prompt; a signature costs one biometric approval |
| Malware lies about origin to the phone | Phone displays the origin from clientDataJSON and the user sees it |
| Attacker steals the phone | mTLS identity is per-device; revoke the node, re-provision the key |
| Tailnet attacker on the same network | mTLS pinned to the laptop identity; no other node can connect |
| User is phished into approving | The phone shows the real origin, so approval is informed |

## Open questions for the first build session

1. ~~Does the Chrome build present here enumerate `uhid` devices for WebAuthn on
   Linux?~~ **ANSWERED 2026-12-31: yes.** Chrome reads `hidraw` through libudev
   and does not filter on transport; a `uhid` device appears as `/dev/hidrawN`
   and is enumerated normally. Confirmed on this machine with the user's own
   `chrome://device-log`. The original worry was a snap/AppArmor confinement
   bug, not a Chrome limitation. Full writeup in `docs/design/DECISIONS.md`.
2. ~~Tailscale on Android: can `gruntd` bind a gRPC listener on the tailnet IP
   and get a cert the laptop can pin?~~ **ANSWERED 2027-01-01: the networking
   half is yes.** The phone is on the tailnet at `100.101.179.78`, the laptop
   at `100.108.177.46`, and both `ping` and `tailscale ping` reach it directly
   over IPv6 with no relay (~53 ms). No `tsnet` embedding is needed. The mTLS
   certificate detail is the only part left, and it is a later step.
3. Does StrongBox on the target phone support `setUserAuthenticationRequired`
   with a per-use auth for EC keys, or does it require an auth-per-use token
   flow? **Answered by hardware rather than by code: the phone has no StrongBox
   at all.** The TEE is the only option. See `docs/design/DECISIONS.md`.
4. ~~`libfido2-dev` and `fido2-tools` are not installed.~~ Installed and used;
   `fido2-token -L` lists the virtual device.

## Decisions taken since this file was written

- The CTAPHID layer is **not** hand-written. `soft-fido2-transport` provides the
  UHID device and CTAPHID framing. See `docs/design/DECISIONS.md`.
- The udev rule matches on `KERNELS=="0003:1209:F1D0.*"`, not on
  `ATTRS{idVendor}`, which never matches a `uhid` device.
- Naming: laptop binary `grunt`, phone daemon `gruntd`, contract `grunt-proto`.
