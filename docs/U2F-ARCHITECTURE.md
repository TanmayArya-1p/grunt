# Architecture: U2F support

Status: **built.** `sudo` via PAM was built too, then removed on its merits; see
[`design/PAM-CONSIDERED.md`](design/PAM-CONSIDERED.md).

## What was built

| Item | State |
| --- | --- |
| CTAPHID INIT caps byte pinned | Done, `grunt/tests/ctaphid_contract.rs`, mutation-checked |
| Protocol tagged on the wire | Done, `Protocol` enum in `proto/grunt.proto`, `Frame.protocol` |
| CTAP1 refused with `0x6D00` | Done, `AuthenticatorDispatcher` on the phone |
| Fast failure for an unreachable phone | Done, 1 s connect budget, `GrpcPhone::reachable()` |
| Honest approval screen for a local login | Done, `RelyingParty` classifies the identifier |
| PAM wiring for `sudo` | **Removed.** Reasoning in `design/PAM-CONSIDERED.md` |

The fast-failure work was motivated by `sudo`, and outlives it: a caller waiting
on a login should still learn quickly that the phone is not there. The `RelyingParty`
classifier was built for `pam://` identifiers and is now unused in practice, but
kept because it is correct and a future local-login integration would need it.

The one decision worth keeping from the `sudo` work:

- **Unreachable timeout: 1 second.** A caller falls back in about a second,
  which is a visible pause rather than a hung terminal. Tests pin it as
  short enough to fall through and an order of magnitude below the transaction
  budget.

The PAM side was built and then removed on its merits. The reasoning, and the
lockout rules if you want it anyway, are in
[`design/PAM-CONSIDERED.md`](design/PAM-CONSIDERED.md).

## The headline: no CTAP1 code is needed

I set out to plan a U2F/CTAP1 core. Reading libfido2's actual dispatch code says
that would be wasted work.

**libfido2 uses CTAP2 with `pam_u2f`, and our device already speaks CTAP2.**

This was verified against libfido2 source rather than inferred, because the
whole plan turns on it. The chain:

1. `src/hid_linux.c:is_fido()` reads the HID report descriptor from
   `/dev/hidrawN` and requires `usage_page == 0xf1d0`. Nothing else.
2. On open, `fido_dev_open_rx()` (`src/dev.c:170`) does
   `fido_rx(dev, CTAP_CMD_INIT, &dev->attr, sizeof(dev->attr), ms)`.
   `dev->attr` is a `fido_ctap_info_t` (`src/fido/types.h:338`), which is
   **the CTAPHID INIT response parsed as a struct**:

   ```c
   struct fido_ctap_info {
       uint64_t nonce; uint32_t cid;
       uint8_t protocol, major, minor, build;
       uint8_t flags;   /* capabilities; see FIDO_CAP_* */
   }
   ```

3. `fido_dev_is_fido2()` is `dev->attr.flags & FIDO_CAP_CBOR`, and
   `FIDO_CAP_CBOR = 0x04` (`src/fido/param.h:101`).
4. If that bit is set, `open` calls `getInfo` and uses CTAP2 for everything
   after. If `getInfo` fails **and** the U2F fallback is enabled, it calls
   `fido_dev_force_u2f()` and degrades (`src/dev.c:195-210`).

Our INIT response advertises `caps = 0x04`, verified on the wire in
`docs/TROUBLESHOOTING.md`. So the bit is set, CTAP2 is used, and the only hard
requirement is that **`getInfo` keeps succeeding**.

### What this means

The U2F protocol work drops out. What remains is small, and is mostly about
making the existing CTAP2 path reachable from PAM, plus fixing one thing that
is currently wrong.

| Originally planned | Actually needed |
| --- | --- |
| `Ctap1Core`: U2F APDUs | **Nothing.** Unused by libfido2 here. |
| `U2fApdu` codec | **Nothing.** |
| `AuthenticatorDispatcher` | **Still needed**, but for a different reason: see below. |
| Protocol tag in the wire contract | **Still needed**, for correctness. |
| Attestation certificate | **Nothing.** That is a U2F-registration concern. |

## Two real problems, both already present

Neither is about U2F. Both are latent bugs that this work would surface.

### 1. The INIT caps byte must not change

`0x04` in that byte is now load-bearing for `pam_u2f`. If a future change drops
CBOR from the advertised capabilities, libfido2 silently falls back to U2F, and
this device does not implement U2F: so `pam_u2f` would fail in a way that looks
like a broken key rather than a protocol mismatch.

Worth a comment on the constant and a note in `docs/design/DECISIONS.md`, since it is the
kind of thing that looks like a harmless capability flag.

Related: the research also found that `U2F_VERSION` (INS `0x03`) is **not
implemented in libfido2's U2F path at all**, despite being in the spec. So the
fallback path would fail at the first real command regardless. That is a reason
to pin the caps byte rather than a reason to implement U2F.

### 2. The laptop collapses the two CTAPHID channels

`grunt/src/main.rs`:

```rust
Cmd::Cbor | Cmd::Msg => {}   // forwarded identically
```

Verified against `soft-fido2-transport` 0.22.3 (`src/ctaphid.rs`): `Cmd::Msg`
is `0x03` (U2F/APDU) and `Cmd::Cbor` is `0x10` (CTAP2/CBOR), and the crate
hands both to `handle_command` as distinct values. grunt then discards the
distinction.

With no U2F support this is *mostly* harmless, but it is wrong: a client that
sends U2F today gets CTAP2 bytes parsed as an APDU by the phone, and the failure
is a confusing protocol error rather than a clean "unsupported". Tagging the
protocol turns that into an honest refusal.

## What the architecture should be

The organising idea is unchanged: **protocol is a property of the request, not
of the transport.** What changes is that only two protocols exist to route
between, and one of them is "refuse cleanly".

```
┌──────────────────────────────────────────────────────────────┐
│  consumers:  Chrome · ssh · sudo/PAM · gpg · LUKS            │
└──────────────────────────┬───────────────────────────────────┘
                           │  CTAPHID CBOR (0x10) → CTAP2
┌──────────────────────────▼───────────────────────────────────┐
│  grunt (laptop)                                              │
│    UhidDevice · CtapHidHandler   framing, CID, keepalive     │
│         │                                                    │
│         ▼                                                    │
│    PhoneRelay    tags each request with its channel,         │
│                  forwards over gRPC                          │
└──────────────────────────┬───────────────────────────────────┘
                           │  Frame { transaction_id, protocol,
                           │          payload }
┌──────────────────────────▼───────────────────────────────────┐
│  gruntd (phone)                                              │
│    GruntTransportService    framing only                     │
│         │                                                    │
│         ▼                                                    │
│    AuthenticatorDispatcher                                   │
│         ├── Protocol.CTAP2 ──▶ Ctap2Core        (exists)     │
│         └── Protocol.CTAP1 ──▶ clean refusal     (new stub)  │
│                    │                                         │
│                    ▼                                         │
│    CredentialStore · CredentialKeys · ApprovalGate           │
│    (all protocol-agnostic, unchanged)                        │
└──────────────────────────────────────────────────────────────┘
```

The `Ctap1Refusal` stub is worth writing rather than omitting: it makes the
unsupported case explicit, returns the correct U2F status word
(`SW_INS_NOT_SUPPORTED`, `0x6D00`) instead of CTAP2 error bytes, and gives
somewhere for a real implementation to go if a future client needs one.

## What sudo actually needs

Almost nothing new. The pieces:

| Piece | Where | Status |
| --- | --- | --- |
| `pam_u2f.so` | Ubuntu package `libpam-u2f` | install |
| Registration | `pamu2fcfg` → `~/.config/Yubico/u2f_keys` | run once |
| PAM config | `/etc/pam.d/sudo` | edit |
| **CTAP2 `getInfo`** | already works | **done** |
| **CTAP2 `makeCredential`** | already works | **done** |
| **CTAP2 `getAssertion`** | already works | **done** |

So the phone side is already capable. This is the point worth stating plainly:
**the feature is mostly configuration, not code.**

### The user flow

```
$ sudo apt install something
[sudo] password for alice:          ← or, with pam_u2f configured:
Please touch the grunt key...
```

and the phone shows an approval screen. Our existing approval screen already
handles this; it just needs the relying party to read sensibly when there is no
web origin.

### The origin problem

WebAuthn has an origin. `pam_u2f` sets the appId to something like
`pam://$HOSTNAME`. Two consequences:

1. The approval screen would show `pam://victus`, which is at least honest.
2. **If the hostname is in the appId, credentials are per-host.** Rename the
   laptop and the existing key stops matching. Either pin a stable value in the
   PAM config or accept per-host credentials and document it.

This is the most consequential open question and it is a configuration
decision, not a code one.

## The lockout risk

Worse for a phone than for a USB key: a YubiKey does not run out of battery,
lose its tailnet connection, or get its app killed by the OS.

Rules the configuration should hold to:

1. **`sufficient`, not `required`.** Touch is tried first; the password still
   works. This is the safe default and should stay unless there is a reason.
2. **Never `nouserok`.** Documented auth bypass, CVE-2020-24612.
3. **Fast failure when the peer is unreachable.** Our transaction timeout is
   30 s, which is far too long to sit at a `sudo` prompt. The relay should
   report "phone unreachable" in about a second and let PAM fall through.
   This is a real code change and the only one that clearly matters.
4. **Test the escape hatch before it is needed.** A second terminal with a root
   shell already open, or a known-good recovery path.
5. **Never load-bearing on the first `sudo`.** Add the PAM line, keep the
   session open, and prove it in a second terminal.

## A note on how this was verified

Worth recording because it is easy to get wrong. The first read of
`src/dev.c` suggested `attr.flags` was never set for HID devices, which would
have meant libfido2 *always* used U2F and the whole feature was blocked.

That was a misread. `dev->attr` is not the device-info struct; it is
`fido_ctap_info_t`, filled directly by `fido_rx(..., CTAP_CMD_INIT, &dev->attr,
...)`. So `attr.flags` **is** the CTAPHID INIT caps byte. The dispatch is
exactly as described above.

The check that settles it: `flags` is the seventh field of
`struct fido_ctap_info`, and `fido_rx` reads the INIT *response* into it. Our
response's seventh payload byte is `0x04`.

## Prior art

`fido2-ble-bridge` is near-identical and validates the whole design: a daemon
exposing a remote key as a virtual `uhid` device so that "`pam_u2f` and
libfido2 work unchanged", confirmed working for lock screen, `sudo` and
`pkexec` on Ubuntu 24.04, with the same security model as ours. Worth reading
before building.

Krypton took a different route (browser extension plus a `kr` agent) and is dead
since the 2019 Akamai acquisition.

## Open questions

1. **Per-host appId.** Pin a stable value, or accept per-host credentials? A
   rename breaking existing keys is a bad surprise.
2. **The unreachable-peer timeout.** How fast can the relay give up? This is the
   one change that definitely needs code.
3. **Does the approval screen need a non-WebAuthn shape?** `pam://victus` is not
   an origin and should probably not be presented as one.
4. **Should U2F be refused explicitly or silently unsupported?** Leaning to
   explicit: `0x6D00` is a clearer failure than a protocol error.
5. **Does the caps byte need pinning in a test?** Leaning yes: it is one bit
   between working `sudo` and a confusing failure.
