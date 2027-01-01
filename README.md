<div align="center">

<img src="docs/logo.svg" alt="grunt" width="180">

# grunt

**A passkey that lives on your phone, in its trusted hardware.**

Your laptop gets a virtual FIDO2 security key. The private keys are generated in
the phone's TEE and never leave it. A grunt does the work and stays put.

[![CI](https://github.com/TanmayArya-1p/grunt/actions/workflows/ci.yml/badge.svg)](https://github.com/TanmayArya-1p/grunt/actions/workflows/ci.yml)
[![App: MIT](https://img.shields.io/badge/app-MIT-blue.svg)](LICENSE)
[![Daemon: AGPL--3.0](https://img.shields.io/badge/daemon-AGPL--3.0-blue.svg)](grunt/LICENSE)
![Platform](https://img.shields.io/badge/platform-Linux%20%2B%20Android-informational)

</div>

---

## What this is

**A passkey that lives on your phone, in its trusted hardware.**

Your phone becomes a security key for your laptop. The private keys are generated
inside the phone's TEE (or StrongBox, where present) and never leave it. Every
signature happens on the phone, after you approve it.

Your laptop sees an ordinary FIDO2 security key, so your browser, `ssh` and
`sudo` work without patching anything.

### Why the hardware part matters

A passkey is only as good as the thing holding its private key. If that is a
file, it can be copied, and the copy is indistinguishable from the original.
Binding the key to hardware is what makes a passkey a *credential* rather than a
secret.

Phones are the only hardware keys most people own, and they already have the
right parts: a secure element that will not export key material, and a biometric
sensor the platform trusts. grunt connects the two to standards your laptop
already speaks.

In fingerprint mode the key is created with `setUserAuthenticationRequired(true)`,
so the Keystore itself refuses to sign without a fresh biometric authorisation. A
compromised app cannot talk it round. The other approval modes are weaker, and
the app marks them in amber on every screen rather than hiding it in Settings.

## What you can do with it

Same job as a YubiKey, using the hardware you already carry. Concretely:

- **Log into websites** with a passkey, without a password. Chrome and Firefox
  see it as an ordinary security key.
- **Use SSH keys** that live in hardware, so `~/.ssh/id_ed25519_sk` cannot be
  copied off the machine.
- **Run `sudo`** with a phone approval instead of a password, and still keep the
  password as a fallback.
- **Carry one device** rather than a key that lives in a drawer and is gone when
  you are somewhere else.

## How it works

Two pieces, and you only have to think about one of them.

**On the laptop:** a small daemon that pretends to be a USB security key. Your
browser, `ssh` and `sudo` talk to it through the normal FIDO2 path, so nothing
needs patching.

**On the phone:** the app, which holds the actual keys in the Keystore and asks
you to approve each request.

They talk over your tailnet, so the phone does not need to be plugged in or even
on the same network. The laptop sends a request; the phone shows it to you and
signs only if you approve.

The design notes, if you want them, are in
[`ARCHITECTURE.md`](ARCHITECTURE.md) and [`docs/design/`](docs/design/).
Open work is in [`ROADMAP.md`](ROADMAP.md), and what to do when something breaks
is in [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md).

## What it looks like

<p align="center">
  <img src="docs/screenshots/approval.png" width="30%" alt="The approval screen: the site being signed in to, a warning that shake approval is app-checked, a countdown, and Deny/Approve">
  <img src="docs/screenshots/devices.png" width="30%" alt="Devices: where this phone is serving, and the saved laptop">
  <img src="docs/screenshots/settings.png" width="30%" alt="Settings: approval mode and window">
</p>

The approval screen is the one that matters, and it is the whole reason to keep
keys on a phone rather than a laptop. It names the site in full, states plainly
whether the key is hardware-bound or app-checked, and blocks until you decide.
The phone draws it, so the machine making the request cannot influence what it
says or draw over it.

## Why not just use a YubiKey

A YubiKey is excellent. This exists for two specific reasons.

**It is already with you.** A security key only protects you if you have it. A
key in a drawer at home is not protecting the laptop you took to a café.

**It has a screen.** This is the part a YubiKey cannot do. When a site asks for
a signature, your phone can show you the full domain and whether the key is
hardware-bound, and wait for you to decide. A YubiKey blinks. This is the whole
reason to keep keys on a phone rather than a laptop: the phone has a display the
requesting machine cannot reach or draw over.

### How the security model compares

The same shape, with different hardware underneath:

| | YubiKey | grunt |
| --- | --- | --- |
| **Key storage** | Discrete secure element | Phone Keystore: TEE, or StrongBox where present |
| **Key is non-exportable** | Yes | Yes |
| **Per-signature gesture** | Physical touch | Fingerprint, or a deliberate double shake |
| **Gesture verified by hardware** | Yes, a capacitive button | Fingerprint mode: yes. Shake mode: by the app |
| **Speaks CTAP2** | Yes | Yes |
| **Works with unmodified browsers/SSH** | Yes | Yes, via a virtual USB device |
| **Physical presence required** | The key must be plugged in | The phone must be reachable on your tailnet |
| **Attestation** | Vendor certificate | Self-attestation, all-zero AAGUID |
| **Attack surface** | Firmware you cannot inspect | An app, a daemon, and your tailnet |
| **Cost** | ~$50 | Your phone |

### Where it is genuinely weaker

Being straight about this matters more than the table:

- **No vendor attestation.** The AAGUID is all-zero and the attestation
  statement is empty. Sites that inspect the attestation chain (rare, mostly
  enterprise) cannot tell what this device is. It cannot pretend to be a YubiKey
  and does not try.
- **Shake mode is not hardware-verified.** A YubiKey's button is a physical
  circuit. In shake mode, *the app* decides whether a gesture happened, so
  malware inside the app's own process could in principle approve on its own.
  Fingerprint mode does not have this weakness: the Keystore itself refuses to
  sign without an authentication token.
- **The tailnet is in the trust path.** A compromise of your Tailscale identity
  is a compromise of the transport. mTLS pinning is planned and not yet
  implemented.
- **The phone must be awake.** Android suspends backgrounded apps, so a killed
  app means no signatures until it is reopened.

### Where it is genuinely better

- **It is always with you.** The failure mode of a hardware key is that it is
  not in your bag.
- **The origin is shown at approval time.** You see which site is asking, on a
  screen the laptop cannot draw on.
- **You can have as many passkeys as your phone holds.** No second key to buy
  for a backup.
- **It is inspectable.** Every line of this is on your machine.

## Install

Two halves: the app on your phone, and the daemon on your laptop. The phone goes
first, because the laptop needs the address the phone is serving on.

### 1. The phone

Download the APK from [Releases](https://github.com/TanmayArya-1p/grunt/releases)
and open it. Android will warn about installing from an unknown source, which is
expected for anything not from the Play Store.

Or build it yourself:

```sh
cd gruntd
./gradlew :app:assembleDebug
adb install -r -d app/build/outputs/apk/debug/app-debug.apk
```

Open the app. It walks through the two things it needs — notifications, and
optionally a fingerprint — then starts listening. **Note the address under
"Serving at" on the Devices screen.** The laptop needs it.

### 2. The laptop

Needs a Rust toolchain; the installer will offer to set one up if you do not have
one.

```sh
curl -fsSL https://raw.githubusercontent.com/TanmayArya-1p/grunt/main/install.sh | bash
```

Or, to read it first, which you should:

```sh
curl -fsSL https://raw.githubusercontent.com/TanmayArya-1p/grunt/main/install.sh -o install.sh
less install.sh
bash install.sh
```

It builds the daemon, installs it to `~/.local/bin`, grants access to
`/dev/uhid`, and logs everything to `~/.local/state/grunt/install.log`.

Give it the address from step 1:

```sh
echo http://100.x.y.z:50051 > ~/.local/state/grunt/endpoint
```

### 3. Run it

In the foreground, to see what happens:

```sh
GRUNT_PHONE_ENDPOINT=$(cat ~/.local/state/grunt/endpoint) grunt
```

Or as a background service that starts at login:

```sh
bash install.sh --systemd
```

**Log out and back in once** after installing, so the `uhid` group takes effect.
Until then the daemon cannot open `/dev/uhid`.

Check it is visible to your tools:

```sh
./probe-discovery.sh     # can libfido2 see the device?
fido2-token -L           # lists it, if the above passed
```

#### Installer flags

| Flag | Effect |
| --- | --- |
| *(none)* | Asks whether to configure `sudo`, if `libpam-u2f` is installed |
| `--sudo` | Configure `sudo` as well, without asking |
| `--no-sudo` | Only the virtual device. Browsers and ssh, no `sudo` |
| `--systemd` | Run the daemon as a user service that starts at login |
| `-y` | Take the defaults; do not prompt |
| `--uninstall` | Remove the daemon, the udev rule and the `sudo` line |

Re-running upgrades in place. It reuses the checkout and keeps your endpoint, so
it is safe to run again after a `git pull`.

### 4. `sudo` (optional)

Install `libpam-u2f` first:

```sh
sudo apt install libpam-u2f     # Debian, Ubuntu
sudo dnf install pam-u2f        # Fedora
```

Then:

```sh
bash install.sh --sudo
```

**Read [`docs/PAM-SUDO.md`](docs/PAM-SUDO.md) before you do this.** The script
keeps your password as a fallback, never writes `nouserok`, and refuses to run
without a root shell already open, so a mistake is recoverable rather than a
lockout. It is still a change to `/etc/pam.d/sudo`, and that file can lock you
out of `sudo`, `su` **and login at once**.

Test it in a **new terminal**, with a root shell open in another:

```sh
sudo -k; sudo true
```

Expected: a prompt on your phone. Approve it and `sudo` proceeds. If the phone is
unreachable, you get the password prompt after about a second.

To undo it at any point:

```sh
sudo sed -i '/pam_u2f/d' /etc/pam.d/sudo
```

## Using it

### In a browser

Nothing to configure. Chrome and Firefox both see the virtual device as a
normal `/dev/hidrawN` and use it for WebAuthn automatically.

To try it, [`tools/webauthn-probe.html`](tools/webauthn-probe.html) is a minimal
page that registers and signs. Serve it over `http://localhost`, because WebAuthn
requires a secure context and `localhost` is the one exception to the HTTPS rule.

### With SSH

```sh
ssh-keygen -t ed25519-sk -f ~/.ssh/id_ed25519_sk
ssh-copy-id -i ~/.ssh/id_ed25519_sk.pub you@host
ssh -i ~/.ssh/id_ed25519_sk you@host
```

### With `sudo`

Setup is covered above; the short version is `bash install.sh --sudo`. Once it
is done, `sudo` accepts a phone approval **or** your password.

The password never goes away. `pam_u2f` is installed as `sufficient`, so any
failure falls through to `pam_unix` below it: a phone that is flat, asleep, or
off the tailnet costs you one touch attempt and then you type your password.

Two things this deliberately does not do:

- **It never writes `nouserok`.** That option makes authentication *succeed*
  when the user is missing from the authfile, including when the authfile is
  malformed. It is a bypass, not a fallback, and carries
  [CVE-2020-24612](https://www.redhat.com/security/cve/cve-2020-24612).
- **It never uses `required`.** A phone is a network device with a battery, not
  a key in a drawer. Under `required`, anyone who blackholes the traffic denies
  you `sudo` on your own machine, and a flat battery locks you out.

Unreachable is detected in about a second rather than the full 30-second
transaction budget, which is what makes the fall-through actually work. See
[`docs/PAM-SUDO.md`](docs/PAM-SUDO.md) for the lockout rules and recovery, and
[`docs/U2F-ARCHITECTURE.md`](docs/U2F-ARCHITECTURE.md) for why no CTAP1 code was
needed.

If in doubt whether libfido2 can see the device at all:

```sh
./probe-discovery.sh
```

### Buying yourself an approval window

By default every signature needs a gesture. After one approval, further
signatures for the **same site** inside a window (15 minutes by default, set in
Settings) are not asked for again.

The window is wall-clock and per-site. Nothing extends it: not motion, not
location, not being at your desk. That is deliberate — a rule an attacker can
keep alive by supplying an input is not a gate, it is a delay. See
[Rejected designs](docs/design/PLAN.md#rejected-designs).

## Approval modes

Set in the app's Settings. They differ in **who verifies the gesture**, which
decides whether the key can be hardware-bound at all.

| Mode | Gesture | Verified by | Key bound to hardware | Works locked |
| --- | --- | --- | --- | --- |
| **Fingerprint** | Fingerprint | The Keystore | Yes | No |
| **Shake twice** | Double shake | The app | No | Yes |
| **None** | — | Nothing | No | Yes |

They cannot be mixed. A key created with `setUserAuthenticationRequired(true)`
refuses to sign without a Keystore token, and only a fingerprint prompt can
produce one, so only Fingerprint mode can use hardware-bound keys. Choosing
Shake gives up that binding in exchange for working from the lock screen.

Use **Fingerprint** unless you have a reason not to.

## Building from source

```sh
git clone https://github.com/TanmayArya-1p/grunt
cd grunt

# Laptop side
cargo build --release --manifest-path grunt/Cargo.toml

# Phone side
cd gruntd && ./gradlew :app:assembleDebug
```

Requires Rust 1.75+, JDK 17 or 21 (AGP 8.5 rejects 25), and the Android SDK
with `platforms;android-35`.

## Testing

```sh
# Rust: 28 unit + integration tests
cargo test --manifest-path grunt/Cargo.toml --features test-support

# Kotlin: 137 tests, no device needed
cd gruntd && ./gradlew :app:testDebugUnitTest
```

End to end against real hardware, from `grunt/examples`:

```sh
cargo run --example e2e_getinfo -- http://100.x.y.z:50051
cargo run --example e2e_register -- http://100.x.y.z:50051 webauthn.test
cargo run --example e2e_assert -- http://100.x.y.z:50051 webauthn.test <id> <key>
```

`e2e_assert` verifies the ECDSA signature and checks `rpIdHash`, so a pass
means the whole path works. See [docs/TESTING-WEBAUTHN.md](docs/TESTING-WEBAUTHN.md).

## Project layout

```
grunt/                  the laptop daemon (Rust)
gruntd/                 the phone app (Kotlin, Compose)
proto/                  the wire contract, compiled by both
udev/                   the rule that grants /dev/uhid
tools/                  a WebAuthn test page for the browser path

install.sh              the laptop installer (see Install)
setup-udev.sh           grant /dev/uhid access; --check reports state
probe-discovery.sh      check that libfido2 can see the device

docs/
  TROUBLESHOOTING.md    failure modes and what they actually mean
  PAM-SUDO.md           configuring sudo, and the lockout rules
  TESTING-WEBAUTHN.md   testing the browser path end to end
  U2F-ARCHITECTURE.md   why no CTAP1 code was needed
  design/               planning notes and the decision log

ARCHITECTURE.md         what each component does
```

The two scripts worth knowing about when something is wrong:

```sh
./probe-discovery.sh      # can libfido2 see the device at all?
./setup-udev.sh --check   # is /dev/uhid access correctly in place?
```

Neither needs root and neither changes anything.

## Status

Working and verified on real hardware: the virtual HID device, CTAPHID framing,
the gRPC transport over the tailnet, credential creation, and assertions whose
signatures verify. 184 Kotlin tests and 49 Rust tests pass.

Honest gaps:

- **The `sudo` configuration is written but not applied here.** The script is
  tested and shellcheck-clean, and the code path is covered, but `libpam-u2f`
  is not installed on the development machine, so nobody has actually run
  `sudo` through the phone. Treat the `--sudo` path as reviewed, not proven.
- **mTLS is not implemented.** The transport is plaintext, protected only by
  being on your tailnet. Anything on that tailnet can reach the daemon.
- **The phone has no StrongBox support on many devices**, including the one this
  was developed against. Keys are TEE-backed, which is hardware but not a
  discrete element.
- **No vendor attestation**, as above.
- **Reinstalling loses your passkeys' registrations.** Credentials created under
  one approval mode cannot sign under another, so switching modes means
  re-registering with each site.
- **The app is not on F-Droid yet.** Metadata and store listing are written and
  in the repository; the submission has not been filed. See `fdroid/`.

## Licence

Two programs, two licences, and the split is forced by one dependency:

| Component | Licence |
| --- | --- |
| `gruntd/` — the Android app | MIT |
| `grunt/` — the laptop daemon | AGPL-3.0 |

The app is MIT because it has no copyleft dependency: its whole tree is
AndroidX and gRPC, all Apache-2.0.

The daemon is AGPL-3.0 because it links `soft-fido2-transport`, which is
AGPL-3.0. That crate is the virtual UHID device and the CTAPHID framing, so
there is no way around it short of reimplementing both.

In practice this costs nothing: the daemon is built from source on the machine
that uses it and never redistributed, so the network clause is never triggered.
See [LICENSING.md](LICENSING.md) for the full reasoning.

The mascot is an original drawing.
