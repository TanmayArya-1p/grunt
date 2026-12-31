# Architecture: U2F (CTAP1) support and sudo authentication

Status: **plan, not built.** This describes what would be required, the module
boundaries, and the abstractions that keep them from leaking. Nothing here has
been implemented.

## Why this is wanted

Today grunt authenticates WebAuthn over CTAP2. The gap is everything that still
asks for a password:

- `sudo`
- the disk-unlock prompt
- graphical login
- `su`

Those all go through PAM, and the PAM module that knows about security keys
talks **CTAP1/U2F**, not CTAP2. So the phone has to learn a second protocol.

The goal is not "U2F as a separate feature". It is: **one phone, one gesture,
works everywhere a security key works.** The abstraction has to make the
protocol difference invisible above the transport layer.

## What already exists, and what that means

Three findings from reading the current code, which shape the plan.

### 1. The laptop already collapses the two CTAPHID channels

`grunt/src/main.rs`:

```rust
fn handle_command(&mut self, cmd: Cmd, data: &[u8]) -> ... {
    match cmd {
        Cmd::Cbor | Cmd::Msg => {}   // forwarded identically
        ...
    }
    phone.transact(cid, data)
}
```

CTAPHID has two application channels, confirmed distinct in
`soft-fido2-transport` 0.22.3 (`src/ctaphid.rs`):

| Channel | `Cmd` variant | Value | Carries |
| --- | --- | --- | --- |
| `MSG` | `Cmd::Msg` | `0x03` | CTAP1/U2F (raw APDU) |
| `CBOR` | `Cmd::Cbor` | `0x10` | CTAP2 (CBOR-encoded) |

The crate already distinguishes them and hands both to `handle_command`. grunt
then collapses them into one opaque blob for the phone, which works for CTAP2
and **will silently mis-handle U2F**, because the phone cannot tell which
protocol a request is in without being told.

This is the first thing to fix, and it is the reason the transport contract
needs a version. The good news: the information is available and being
discarded, so nothing has to be reverse-engineered.

### 2. `StoredCredential` has no protocol discriminator

```kotlin
data class StoredCredential(
    val credentialId: ByteArray,
    val rpId: String,
    val userHandle: ByteArray,
    val keyAlias: String,
    val signCount: Long = 0,
    val createdAt: Long = 0,
)
```

A CTAP2 credential is identified by a credential id the RP chose to store. A U2F
credential is identified by a **key handle** derived from the device master
secret. Same idea, different derivation, and the two must never be confused: a
U2F request that matched a CTAP2 credential would sign the wrong thing.

### 3. The dispatcher seam already exists

`GruntTransportService` has:

```kotlin
internal var handler: suspend (ByteArray) -> ByteArray = { core.handle(it) }
```

That is a single function boundary between "bytes arrived" and "bytes
answered". It is the right place to put a protocol dispatcher, and it means the
transport does not need to change.

## The layering

The organising idea: **protocol is a property of the request, not of the
transport.** Each layer below the dispatcher should be unaware of which protocol
is above it.

```
┌───────────────────────────────────────────────────────────────┐
│  consumers                                                    │
│  Chrome · ssh · sudo/PAM · gpg · LUKS                          │
└───────────────────────────┬───────────────────────────────────┘
                            │  CTAP2 (CBOR)   or   CTAP1 (APDU)
┌───────────────────────────▼───────────────────────────────────┐
│  grunt (laptop)                                               │
│                                                               │
│    UhidDevice          soft-fido2-transport                   │
│    CtapHidHandler      framing, CID, keepalive                │
│         │                                                     │
│         ▼                                                     │
│    PhoneRelay          ← the seam. Tags each request with     │
│                          its protocol, forwards over gRPC      │
└───────────────────────────┬───────────────────────────────────┘
                            │  gRPC Frame { transaction_id,
                            │               protocol, payload }
┌───────────────────────────▼───────────────────────────────────┐
│  gruntd (phone)                                               │
│                                                               │
│    GruntTransportService   framing only, protocol-agnostic    │
│         │                                                     │
│         ▼                                                     │
│    AuthenticatorDispatcher  ← NEW. Reads the protocol tag,    │
│         │                     routes. The only place that     │
│         │                     knows both protocols exist.     │
│         ├──────────────┬──────────────┐                       │
│         ▼              ▼              ▼                       │
│    Ctap2Core      Ctap1Core      (future)                     │
│         │              │                                      │
│         └──────┬───────┘                                      │
│                ▼                                              │
│         CredentialStore   one store, protocol-tagged rows     │
│                │                                              │
│                ▼                                              │
│         CredentialKeys    Keystore, protocol-agnostic         │
│                │                                              │
│                ▼                                              │
│         ApprovalGate      one gesture, protocol-agnostic      │
└───────────────────────────────────────────────────────────────┘
```

### The two additions

| Module | Where | Job | Depends on |
| --- | --- | --- | --- |
| `PhoneRelay` | laptop | Tag requests with a protocol, forward, return | `Phone` trait (exists) |
| `AuthenticatorDispatcher` | phone | Route by protocol | `Ctap2Core`, `Ctap1Core` |
| `Ctap1Core` | phone | U2F APDUs | store, keys, gate |
| `U2fApdu` | phone | APDU parse/serialise | nothing |

## Module boundaries, and why they are where they are

### `U2fApdu` — pure codec, no dependencies

Isolated because U2F's binary format is the fiddliest part and the most worth
testing on its own. Two APDU shapes, both little-endian in places where that is
surprising:

- **Register request**: `CLA INS P1 P2 Lc [challenge(32) || appId(32)] Le`
- **Register response**: `05 || pubkey(65) || khlen(1) || keyHandle || cert || sig`

The response is a **TLV-ish concatenation with no length prefixes**, which is
where implementations usually go wrong: the certificate runs to a length byte
and the signature is everything after. Getting this wrong produces a response
that parses locally and fails at PAM.

No dependencies, so it is testable with plain assertions and no Android.

### `Ctap1Core` — protocol logic, depends on the store and the gate

Deliberately mirrors `Ctap2Core`'s shape:

```kotlin
class Ctap1Core(
    private val approvalGate: ApprovalGate,
    private val keys: CredentialKeys,
    private val credentials: CredentialStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun handle(apdu: ByteArray): ByteArray
}
```

Same three collaborators as `Ctap2Core`, because U2F needs exactly what CTAP2
needs: somewhere to put credentials, somewhere to keep keys, and someone to ask.
The parallel is the point: if the two cores need *different* collaborators, the
abstraction is leaking.

### `AuthenticatorDispatcher` — the only module that knows both protocols exist

```kotlin
class AuthenticatorDispatcher(
    private val ctap2: Ctap2Core,
    private val ctap1: Ctap1Core,
) {
    fun handle(protocol: Protocol, payload: ByteArray): ByteArray = when (protocol) {
        Protocol.CTAP2 -> ctap2.handle(payload)
        Protocol.CTAP1 -> ctap1.handle(payload)
    }
}
```

That is the whole thing. Everything above it passes a protocol tag, everything
below it takes bytes. **No other module gains a branch on protocol.**

### The transport contract change

`proto/grunt.proto` gains one field:

```proto
enum Protocol {
  PROTOCOL_UNSPECIFIED = 0;
  PROTOCOL_CTAP2 = 1;   // CBOR, from CTAPHID_CBOR (0x10)
  PROTOCOL_CTAP1 = 2;   // APDU, from CTAPHID_MSG (0x03)
}

message Frame {
  bytes transaction_id = 1;
  FrameType type = 2;
  bytes payload = 3;
  Protocol protocol = 4;   // NEW
}
```

`UNSPECIFIED` is deliberate: a request with no protocol is a bug, and an
unrecognised value should fail loudly rather than default to CTAP2. The existing
`UNSPECIFIED` handling in `FrameType` already sets this precedent.

## What U2F actually requires

Resolved by the research in `docs/u2f-research.md`; the short version, pending
confirmation:

| Requirement | Notes |
| --- | --- |
| `CTAPHID_MSG` (0x03) | U2F rides this, not `CBOR`. Already reaches the phone, currently mistagged. |
| `U2F_VERSION` (INS 0x03) | Trivial. PAM calls it to probe. |
| `U2F_REGISTER` (INS 0x01) | Generates a key handle and an attestation certificate. |
| `U2F_AUTHENTICATE` (INS 0x02) | Has a **check-only** mode (`P1 = 0x07`) that answers "do you know this handle" without signing, and an enforce mode (`P1 = 0x03`) that signs. |

The check-only mode matters for UX: `pam_u2f` probes before prompting, and a
device that mishandles it produces a confusing double-prompt.

### The attestation problem

U2F registration returns a **certificate**, not a bare signature. Options:

1. **Self-signed certificate**, generated on first use and stored. Honest, and
   `pam_u2f` does not verify the chain: it stores the public key and compares.
   This is almost certainly enough.
2. Ship a fixed certificate. Worse: it implies a vendor identity that does not
   exist, which this project has already refused to fake for CTAP2
   (`aaguid` is all-zero for exactly this reason).

Option 1, and say so in the docs.

## Sudo, concretely

The user-facing flow, which is the part that decides whether this is worth
building:

```
$ sudo apt install something
[sudo] password for alice:
```
with `pam_u2f` configured, becomes:

```
$ sudo apt install something
Please touch the grunt key...
```
and the phone shows the approval prompt.

### The lockout risk, and the mitigation

If `pam_u2f` is `required` and the phone is dead, **there is no way to sudo**.
That is a real risk for a phone-based authenticator in a way it is not for a USB
key: a YubiKey does not run out of battery or lose its tailnet connection.

Rules the design should hold to:

1. **`sufficient`, not `required`.** The touch is tried first; the password
   still works. This is the default for a reason.
2. **A documented escape hatch**, tested before it is needed: a root shell kept
   open, or a recovery user with no `pam_u2f`, or a `sudo` rule that
   re-enables the password.
3. **A timeout, not an indefinite wait.** If the phone does not answer in a few
   seconds, fall through to the password rather than hanging the terminal.
4. **Never require it for the first `sudo` after install.** Prove it works
   before it is load-bearing.

The most user-friendly configuration is probably: touch **or** password, with
the key preferred. That is `sufficient` with `pam_deny`-free ordering.

## Open questions

1. **Does `pam_u2f` accept CTAP2?** If it does, the whole CTAP1 core is
   unnecessary and the work is much smaller. The research should settle this;
   the belief is that it speaks U2F, because it predates CTAP2 and uses
   `fido_dev_force_u2f` in places.
2. **Where does the app ID come from for a TTY?** WebAuthn has an origin. U2F
   has an appId, which for PAM is a fixed string. What should the approval
   screen show when there is no meaningful origin?
3. **Is the check-only probe worth implementing?** It is a small amount of
   protocol for a better prompt, but only if `pam_u2f` actually uses it.
4. **Do U2F credentials belong in the same store as passkeys?** One store with a
   protocol column is simpler; two stores avoid any chance of cross-protocol
   confusion. Leaning to one store with a discriminator, since the approval
   screen should list everything.
5. **Should the phone prompt distinguish the two?** A U2F prompt for `sudo` has
   no origin, so the screen would say something like "sudo on victus". That is a
   different-shaped approval screen from the WebAuthn one.
