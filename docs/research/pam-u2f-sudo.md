# Using a FIDO2/U2F key for `sudo` on Ubuntu

> **Superseded.** This research concluded that `pam_u2f` is technically the
> right vehicle, and it is. The idea was then rejected anyway, for reasons that
> are not technical: see
> [`../design/PAM-CONSIDERED.md`](../design/PAM-CONSIDERED.md).
>
> Kept because the protocol findings below remain correct and useful, and
> because "we checked, and it would have worked" is worth recording next to
> "we decided not to".

Research for `grunt`. Sources: the [`Yubico/libfido2`](https://github.com/Yubico/libfido2)
and [`Yubico/pam-u2f`](https://github.com/Yubico/pam-u2f) trees, at the versions
this machine runs or would install (`libfido2-1 1.16.0-2build1`; pam-u2f
`1.4.0-3build1`, Ubuntu `resolute` candidate). `src/` paths are libfido2.

**Bottom line.** `pam_u2f` is the right vehicle. `grunt` already implements
everything it needs (CTAP2 over `CTAPHID_CBOR`); no CTAP1/U2F code is required.
The real work is enumeration correctness, choosing a stable origin, and deciding
passwordless (`sufficient`) versus true 2FA (`required`).

## 1. How pam_u2f works

Ubuntu ships `libpam-u2f` plus `pamu2fcfg`. The module installs as `/lib/x86_64-linux-gnu/security/pam_u2f.so` and is inert until a PAM service file references it. Per-service config is `/etc/pam.d/*`; module-wide defaults go in `/etc/security/pam_u2f.conf` (`name = value`, max 4 KiB, `#` comments).

The module is a thin wrapper over libfido2's public API (`fido_dev_open`, `fido_dev_get_assert`, and `fido_dev_make_cred` in `pamu2fcfg`). It builds no APDUs. **The CTAP1-versus-CTAP2 decision belongs entirely to libfido2**, so a device that satisfies libfido2 satisfies pam_u2f for free.

`pamu2fcfg` builds an RP ID (default `pam://$HOSTNAME`, reused as `appid`), generates a 32-byte client data hash, sets `COSE_ES256` as the credential type (the only type it uses), and calls `fido_dev_make_cred` (`authenticatorMakeCredential`). That RP ID is a synthetic string, not a web origin, which is what separates a PAM credential from a browser credential on the same key.

Authfile format (`man pam_u2f`):

```
<username>:<KeyHandle1>,<UserKey1>,<CoseType1>,<Options1>:<KeyHandle2>,...
```

It stores the **key handle and the public key**, never a private key; verification is a local ECDSA check of the returned signature. Default path is `$XDG_CONFIG_HOME/Yubico/u2f_keys`, else `$HOME/.config/Yubico/u2f_keys`. For system-wide use, give `authfile=` an absolute path such as `/etc/Yubico/u2f_keys` so it is readable as root before the home directory exists.

## 2. Minimum protocol to implement

### The dispatch decision (resolved)

libfido2 chooses CTAP1 or CTAP2 from **one bit in the CTAPHID `INIT` response**, not from a probe. `fido_dev_open()` sends `CTAP_CMD_INIT` (`0x06`); the 17-byte reply is nonce(8) ‖ CID(4) ‖ protocol(1) ‖ version major/minor/build(3) ‖ **caps flags(1)**, and libfido2 stores that byte in `dev->attr.flags` (`src/dev.c`). `fido_dev_is_fido2()` is literally `dev->attr.flags & FIDO_CAP_CBOR`, with `FIDO_CAP_CBOR = 0x04` (`src/fido/param.h`). **Caps bit `0x04` set means CTAP2; clear means U2F/CTAP1.**

`getInfo` is attempted only to refine flags, and forgivingly (`src/dev.c`):

```c
if (fido_dev_is_fido2(dev)) {
    if ((r = fido_dev_get_cbor_info_wait(dev, info, ms)) != FIDO_OK) {
        if (disable_u2f_fallback) goto fail;
        fido_dev_force_u2f(dev);   /* clears FIDO_CAP_CBOR, zeroes flags */
    } else fido_dev_set_flags(dev, info);
}
```

`fido_dev_force_u2f()` clears `FIDO_CAP_CBOR`; `fido_dev_force_fido2()` sets it. `pam_u2f` calls neither and reads whatever `fido_dev_is_fido2()` reports.

**For `grunt`:** advertising `0x04` routes `getAssertion` over **CBOR (`CTAPHID_CBOR` = `0x10`)**. Omitting it routes to the **U2F APDU path over `CTAPHID_MSG` = `0x03`**. `grunt` advertises CTAP2 today, so it takes the CBOR path and needs no CTAP1, as long as `getInfo` keeps succeeding.

### If you also want CTAP1/U2F

`src/u2f.c` sends raw ISO-7816-4 APDUs inside `CTAPHID_MSG` (`0x03`). Only three APDU shapes appear (CLA and P2 always `0x00`):

| Purpose | INS | P1 | Payload |
|---|---|---|---|
| Register | `0x01` `U2F_CMD_REGISTER` | `0x00` | cdh(32) ‖ appid_hash(32) |
| Authenticate (sign) | `0x02` `U2F_CMD_AUTH` | `0x03` `U2F_AUTH_SIGN` | cdh(32) ‖ appid_hash(32) ‖ kh_len(1) ‖ kh |
| Authenticate (check-only) | `0x02` | `0x07` `U2F_AUTH_CHECK` | as above, cdh = 32×`0xff` |

Constants in `src/fido/param.h`; framing in `src/iso7816.c` (header order `cla, ins, p1, p2, lc_hi, lc_lo, lc_lo`, then payload, then a 2-byte `Le` allocated as 0). **`U2F_VERSION` (INS `0x03`) is not implemented in libfido2's U2F path at all.** libfido2 never sends it, so `grunt` does not need it for libfido2 clients, though it is in the U2F spec and cheap to add.

Status words libfido2 acts on (`src/u2f.c`): `0x9000` success; `0x6985` "touch needed", retry; `0x6A80`/`0x6700` unknown key handle; `0x61` `SW1_MORE_DATA` is **not handled**. The retry loop matters: both `do_auth` and `send_dummy_register` run `do { tx; rx; usleep(100ms) } while (sw == 0x6985)`. "Waiting for user presence" is therefore repeated `0x6985` until approval, then `0x9000` plus payload. libfido2's U2F path does not depend on `CTAP_KEEPALIVE` (`0x3b`).

**Response layouts differ sharply.** A register reply is reserved `0x05`, uncompressed P-256 pubkey (65 bytes, leading `0x04`), 1-byte key-handle length, key handle, DER X.509 attestation cert, DER ECDSA signature, then `0x9000`; libfido2 re-wraps this into `fido-u2f`-format `authData` plus a CBOR attestation statement itself (`parse_register_reply`, `encode_cred_authdata`). An authenticate reply is flags(1) ‖ sigcount(4, big-endian) ‖ raw ECDSA signature (rest) ‖ `0x9000`; libfido2 fabricates the CBOR authData from the RP ID hash, flags and sigcount (`authdata_fake`). In one line: **CTAP2 responses are CBOR and the device builds `authData`; U2F responses are raw fixed-layout structs and the library builds `authData`.**

CTAPHID framing is identical on both paths; only the top-level command differs. An init packet is `CID(4) ‖ cmd(1) ‖ len_hi ‖ len_lo` (length is the total payload) in a 64-byte report; continuations are `CID(4) ‖ seq`. Commands: `0x10` `CTAPHID_CBOR` (CTAP2), `0x03` `CTAPHID_MSG` (U2F APDU), plus `INIT` 0x06, `PING` 0x01, `WINK` 0x08, `CANCEL` 0x11, `KEEPALIVE` 0x3b.

### Enumeration caveat

libfido2 does not match on VID/PID. `src/hid_linux.c:is_fido()` opens the hidraw node, reads the HID report descriptor via `HIDIOCGRDESC`, and requires `usage_page == 0xf1d0`. The project's `KERNELS=="0003:1209:F1D0.*"` rule works because the kernel names the device that way, but the descriptor the daemon writes via `UHID_CREATE2` must declare `Usage Page (0xF1D0)` or libfido2 skips the node. Enumeration reportedly works; flagged because a regression here fails silently.

## 3. Alternatives, and whether pam_u2f is right

`pam_u2f` is the right choice: the only mature packaged option, it speaks libfido2 (so `grunt`'s CTAP2 stack already suffices), and it needs no `sudo` changes.

- **`pam_ssh_agent_auth` with a FIDO SSH key.** Authenticates against `ssh-agent`. Needs an `sk-` key loaded, an allowlist, and `SSH_AUTH_SOCK` present at sudo time. Fragile under `sudo -i`, systemd services, GDM and no-session contexts.
- **A custom PAM module over libfido2.** Viable at roughly 200 lines, but you reimplement challenge generation, the authfile, device detection and the retry loop, and you own the security review. Only worth it if pam_u2f's UX is unacceptable. It is not.
- **`pam_exec` calling a script. Do not.** `pam_exec` is a generic "pipe the PAM conversation to a program" hook, not an auth primitive. To authenticate you must read the password from stdin, so plaintext transits a pipe into an arbitrary process; the exit code is one boolean that cannot distinguish "key absent" from "key rejected"; there is no `userpresence`/`userverification` control, no PIN support and no authfile; a hung or crashed script blocks every login; and PAM control flags cannot express "touch only" versus "password plus touch".
- **`systemd-homed` and systemd credentials.** `homectl update --fido2-device=auto` binds a FIDO2 credential to a home directory and exists to derive the LUKS2 volume key via `hmac-secret`, not to authenticate `sudo`. `pam_systemd_homed` cannot authenticate with the token alone: [systemd#17176](https://github.com/systemd/systemd/issues/17176) requests exactly that and is still open, and `uv = false` is hardcoded in `homed`. `systemd-cryptenroll --fido2-device=auto` is the analogous LUKS2 disk-unlock feature, a separate mechanism and future work. Neither helps `sudo`.
- **`sudo` built-in.** Ubuntu's `sudo` ships no FIDO support. All of it is PAM.

## 4. The UX, concretely

**Second factor (default).** `sudo foo` gives the normal password prompt, you type the password, a cue appears, you touch the key. Both are required. This is `auth required pam_u2f.so` after `pam_unix.so` in `/etc/pam.d/sudo`.

**Passwordless (touch only)** needs two changes. First, `auth sufficient pam_u2f.so authfile=... cue` before the `pam_unix.so` line in `/etc/pam.d/sudo`; `sufficient` skips the rest of the stack on success, so `pam_unix.so` becomes the fallback. Second, the authfile's option string must not demand a PIN or UV unless the device provides it. `pamu2fcfg` writes `+presence` by default, meaning user presence only, one touch, no PIN. `+verification` (`-V`) or `+pin` (`-N`) would add a second factor of its own. For `grunt` the phone-side biometric dialog is the user presence and the second factor, so `+presence` maps exactly onto "approve on phone".

**Failure modes and lockout risk**, the real operational hazard:

- With `required` and no key attached, sudo fails cleanly but totally. The module runs a detection pass first (`pam-u2f/util.c` around line 853): a check-only assertion to every attached token, proceeding to a real prompt only if one recognises a configured key handle. No token means nothing found.
- Key present but phone unreachable: `grunt` should fail the CTAP transaction promptly rather than letting its 30 s transaction timeout run, so the user gets a fast deny instead of a hang.
- **Prevention:** always keep `pam_unix.so` reachable. `sufficient` plus password fallback does this automatically. With `required`, add an explicit fallback line, and keep a root shell open in a second terminal while editing PAM. A PAM mistake locks out `sudo`, `su` and login at once.
- **Never use `nouserok` in a security context.** It makes authentication *succeed* when the user is absent from the authfile, or the authfile is missing or malformed. That is a straight bypass. Red Hat assigned [CVE-2020-24612](https://access.redhat.com/security/cve/CVE-2020-24612) to the SELinux-denial plus `nouserok` combination.

**Graceful fallback.** Phone-unreachable is a normal condition (battery, off tailnet, rebooting), unlike a USB key in a drawer. Recommendation: default to `sufficient pam_u2f.so` with the password retained, and have `grunt` fail within a few seconds, not the full 30 s, when the tailnet peer is unreachable. Do not add an automatic "skip auth" path; a fast *failure* is the correct degradation.

## 5. Security analysis

**What it buys.** `pam_u2f` verifies a signature over a fresh random challenge and the RP ID hash. That defeats replay, credential theft at rest (a stolen disk or authfile yields only a public key), phishing and cross-RP relay (the RP ID hash is bound into the signature, so a response for `pam://host` cannot be replayed to a web service or a differently named host), and password reuse and shoulder-surfing. It does **not** protect against a compromised laptop kernel or root (PAM runs as root, the HID transport is in-process), against coercion, or against a malicious PAM config.

**What is new versus a USB key.** The transport is a network.

1. **The channel is attackable.** A USB bus is physically local; a tailnet transport can be MITM'd, replayed or denied by anything reaching the peer. `grunt`'s mTLS with a pinned identity is the mitigation and is load-bearing.
2. **Availability becomes an attack.** An attacker who blackholes the traffic makes `sudo` fail, a denial of service on the admin's own machine under `required`. This is the main argument for `sufficient`.
3. **The approval channel is out-of-band and richer.** The phone shows the RP ID (`pam://$HOSTNAME`) before approval, a genuine gain over a USB key, which shows nothing. It does require the user to understand `pam://laptop` is a legitimate request.
4. **Latency and liveness.** A USB key answers in milliseconds; a phone adds a round trip of about 50 ms plus human approval. libfido2's U2F path retries at 100 ms and CTAP2 uses keepalives, so both tolerate a slow human, but the timeouts must be generous enough not to fail mid-approval.
5. **The authfile is now shared across machines.** `pam://$HOSTNAME` differs per host, so an authfile registered on one machine will not authenticate on another unless `origin=` is pinned. For a roaming phone, pin a stable origin.

**TTY, graphical, SSH.** `pam_u2f` is transport-agnostic: it filters on `fido_dev_info` and talks hidraw directly, so `sudo`, `login`, `gdm-password` and `sshd` behave the same. **TTY and `sudo`** work and are the primary target. **GDM** works, but the authfile must be readable *before* the home directory is decrypted (an authfile under `$HOME` on an encrypted home is the documented lockout case, so use `/etc/Yubico/u2f_keys`). **SSH** works for the server-side PAM stack, but the key must be on the server, which is usually wrong, and the `manual` option that pipes challenges over the SSH channel is documented as being for debugging and FIDO-less SSH sessions. `manual` defeats the anti-phishing property and should not be used in production.

**Requires-the-device-to-be-present.** The detection pass means a present-but-broken key, or a reachable phone returning errors, runs the full touch flow and fails rather than falling back early. `nodetect` skips the check and is documented as *reducing* security: it leaks `pam_u2f`'s presence in the stack and removes the early failure. Detection on is the safer default.

## 6. Prior art

- **Krypton (KryptCo)**, the closest historical analogue: iOS and Android as a U2F/WebAuthn authenticator with keys in the phone's secure enclave, plus `kr` for SSH and PGP and `kr-u2f` bridging the phone to the browser. **Dead.** KryptCo's authentication technology was acquired by Akamai in September 2019, the GitHub org was archived 2024-09-11, and all repos are marked DEPRECATED ("migrate to Akamai MFA"). Critically, Krypton reached U2F through a **browser extension and a paired `kr` agent**, not a virtual HID device, so it never presented to PAM as a real key. That is the gap `grunt` fills.
- **`fido2-ble-bridge` (mos-ks)**, direct prior art and the most important find: a daemon turning a bonded BLE FIDO2 key into a virtual USB FIDO key via the kernel `uhid`, "so `pam_u2f` and libfido2 work unchanged: desktop login, lock screen, `sudo`". Confirmed on Ubuntu 24.04 ARM64 with `pamu2fcfg` and `pam_u2f`, including the login screen and `pkexec`. Its security model matches `grunt`'s: the bridge is a dumb transport that cannot log anyone in, and a compromised bridge can only cause failure, not success. This validates the architecture; the only difference is the remote side, a BLE key rather than a phone over a tailnet. Alive as of writing.
- **`virtual-fido` (bulwarkid, Go)** emulates a CTAP2 USB token as a virtual HID device; useful CTAP2 reference, active. **`rust-u2f` (danstiner, Rust)** emulates a **U2F-only** soft token as a virtual USB HID device on Linux, deliberately CTAP1-only, and is the best reference if `grunt` adds a U2F path. **`softu2f` (macOS)** is a software U2F authenticator backed by the Mac secure enclave; macOS only, no PAM.
- **Not relevant, despite appearing in searches:** **Winkeo (Neowave)** is physical hardware (a USB-C smart-card FIDO2/U2F key, CC EAL5+), and **`andOTP`** and **`Aegis`** are TOTP/HOTP (RFC 6238/4226) authenticators that implement neither U2F, CTAP nor FIDO2, so `pam_u2f` cannot use them.
- **Other PAM modules:** nothing credible. `pam_ssh_agent_auth` is the only real alternative and is a poor fit, as above.

## 7. Open questions

1. **Does `grunt`'s `UHID_CREATE2` report descriptor declare `Usage Page (0xF1D0)`?** libfido2 requires it and ignores VID/PID. Enumeration reportedly works, but this was not re-verified against the current `grunt` source; a regression here fails silently.
2. **Should `grunt` also advertise U2F-only mode?** A device cannot cleanly be both unless it genuinely implements the APDUs. If U2F is added, the `INIT` caps byte must be chosen per build, and libfido2's U2F path adds constraints CTAP2 does not: **ES256 only**, and `rk`/`uv` are rejected with `FIDO_ERR_UNSUPPORTED_OPTION`, as is a missing allow-list.
3. **The `origin` / RP ID for the authfile is not chosen.** `pam://$HOSTNAME` is the default but is per-host, breaking a roaming phone. Pin a stable value such as `pam://grunt` through both `pamu2fcfg -o` and `pam_u2f.so origin=`.
4. **Does pam_u2f's detection pass play well with `grunt`'s keepalive timing?** Detection sends a check-only assertion and expects a fast answer. `grunt`'s 2 s keepalive and 30 s transaction timeout were designed for CTAP2 `getAssertion`, while the U2F check-only path has its own 100 ms pacing and a shorter effective patience. Not verified end to end.
5. **Should the phone-side dialog distinguish a PAM prompt from browser and SSH prompts?** The RP ID (`pam://...` versus `https://...` versus `ssh:`) is the phone's only signal. Showing it verbatim preserves a genuine anti-phishing signal; normalising it destroys one. Design decision, not yet made.
6. **Passwordless (`sufficient`) versus 2FA (`required`) is unchosen.** This is the biggest UX decision and it trades directly against the phone-unreachable failure mode. The recommendation above is `sufficient` with password fallback. Confirm that is acceptable.

---

### Minimum for `sudo` via pam_u2f with the existing CTAP2 device

| Requirement | Verdict |
|---|---|
| CTAP1/U2F APDUs | Not needed. pam_u2f calls libfido2, which sends `getAssertion` over `CTAPHID_CBOR` (0x10). |
| What libfido2 checks | `INIT` response caps bit `0x04`; falls back to U2F if `getInfo` fails. |
| `getInfo` | Must keep working, or the device silently degrades to a U2F path it lacks. |
| Report descriptor | Must declare `Usage Page 0xF1D0`, or libfido2 skips the hidraw node. |
| `pamu2fcfg` | Uses `makeCredential` with COSE ES256; writes `keyhandle,pubkey,ES256,+presence`. |
| `sudo` config | One line in `/etc/pam.d/sudo` plus an authfile; no `sudo` changes. |
| Lockout guard | `sufficient` plus `pam_unix.so` fallback, absolute authfile path, never `nouserok`. |
