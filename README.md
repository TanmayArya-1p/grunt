<div align="center">

<img src="docs/logo.svg" alt="grunt" width="180">

# grunt

**A passkey that lives on your phone, in its trusted hardware.**

Your laptop gets a virtual security key. The private keys are generated inside
the phone's secure hardware and never leave it. A grunt does the work and stays
put.

[![CI](https://github.com/TanmayArya-1p/grunt/actions/workflows/ci.yml/badge.svg)](https://github.com/TanmayArya-1p/grunt/actions/workflows/ci.yml)
[![App: MIT](https://img.shields.io/badge/app-MIT-blue.svg)](LICENSE)
[![Daemon: AGPL--3.0](https://img.shields.io/badge/daemon-AGPL--3.0-blue.svg)](grunt/LICENSE)
![Platform](https://img.shields.io/badge/platform-Linux%20%2B%20Android-informational)

</div>

---

grunt turns your phone into a security key for your laptop. Log into websites
without a password, use SSH keys that cannot be copied off the disk, and approve
`sudo` with your fingerprint instead of typing a password. The phone shows you
what is being asked before it signs anything.

## Contents

- [What this is](#what-this-is)
- [What you can do with it](#what-you-can-do-with-it)
- [How it works](#how-it-works)
- [Why use a phone instead of a TPM?](#why-use-a-phone-instead-of-a-tpm)
- [Why not just use a YubiKey](#why-not-just-use-a-yubikey)
- [What it looks like](#what-it-looks-like)
- [Install](#install)
- [Using it](#using-it)
- [Approval modes](#approval-modes)
- [Honest gaps](#honest-gaps)
- [Licence](#licence)
- [Building from source](#building-from-source)
- [Testing](#testing)

## What this is

Your phone has two things your laptop does not have in one place: a secure chip
that can hold a private key and refuse to hand it out, and a fingerprint sensor
your operating system trusts. grunt connects those to standards your laptop
already speaks.

The two standards this rests on, in plain terms:

- **FIDO2 / WebAuthn** is the passkey system browsers use. A website asks the
  browser for a signature; the browser asks a security key. grunt is that key.
- **CTAP2** is the language a security key speaks back to the browser. The phone
  implements it. Your laptop translates for it.

Your laptop sees an ordinary FIDO2 security key. Chrome, Firefox, `ssh` and
`sudo` work without patching anything.

A passkey is only as good as the thing holding its private key. If that is a
file, it can be copied, and the copy is indistinguishable from the original.
Hardware is what makes a passkey a credential rather than a secret that can walk
away. Phones are the hardware keys most people already own.

## What you can do with it

The same job as a YubiKey (a USB security key you plug into a port), using the
phone in your pocket:

- **Log into websites** with a passkey, no password. Chrome and Firefox see an
  ordinary security key.
- **Use SSH keys** that live in hardware, so `~/.ssh/id_ed25519_sk` cannot be
  copied off the machine.
- **Run `sudo`** with a phone approval instead of a password, keeping the
  password as a fallback.
- **Carry one device** rather than a key that lives in a drawer and is missing
  when you need it.

## How it works

Two pieces, and you only have to think about one of them.

**On the laptop:** a small background program (a daemon, called `grunt`) that
pretends to be a USB security key. It creates a virtual USB device through the
Linux kernel's `uhid` interface, so your browsers, `ssh` and `sudo` talk to it
the normal way. It holds no keys and makes no decisions.

**On the phone:** the app, which holds the actual keys inside the phone's secure
hardware and asks you to approve each request.

They reach each other over your tailnet (a private network between your own
devices, such as Tailscale), so the phone does not need to be plugged in or even
on the same network. The laptop sends a request; the phone shows it to you and
signs only if you approve.

If you want the design notes, they are in [`ARCHITECTURE.md`](ARCHITECTURE.md)
and [`docs/design/`](docs/design/). Open work is in [`ROADMAP.md`](ROADMAP.md),
and what to do when something breaks is in
[`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md).

## Why use a phone instead of a TPM?

Fair question, and the answer is not that TPMs are bad. A TPM (Trusted Platform
Module, the security chip soldered into most modern laptops) is genuinely good at
its job: keeping encryption keys on the machine and in hardware. It is just a
different tool for a different job, and the difference shows up in three places.

**A TPM cannot ask you anything.** It has no screen and no input. When it holds a
key, any process that can reach it can ask for a signature, and the TPM cannot
tell you which website is asking or wait for you to say no. It has no idea what a
website is. grunt's whole point is that the phone has a display and a fingerprint
sensor, so "approve this signature" is a deliberate act, verified by hardware,
rather than a prompt the laptop drew for itself. A piece of malware running as
you can ask a TPM for a signature. It cannot fake a fingerprint on your phone.

**A TPM belongs to one machine.** Back up the laptop, reinstall it, or sit down
at a second one, and the credential is gone or has to be enrolled again. Your
phone travels with you and can serve any machine you own.

**Phone secure hardware was built for exactly this.** Modern phones ship with a
TEE (Trusted Execution Environment: a separate secure processor that runs its own
small operating system, isolated from Android), and many also have StrongBox, a
discrete chip closer in kind to a TPM. Keys stored there are non-exportable, and
grunt creates them with `setUserAuthenticationRequired(true)`, which means the
secure element itself refuses to produce a signature without a fresh fingerprint.
That check happens below Android. A compromised app cannot talk its way around it,
because the app never sees the key.

One honest caveat, and it is in the app's own wording: StrongBox is a bonus, not
a promise. Most phones do not have it, including the one this was developed
against, and grunt falls back to the TEE. That is still hardware-backed and still
non-exportable; it is just not a physically separate chip. There is also no
vendor attestation (a signed statement of which hardware the key is), so unlike a
YubiKey this device cannot prove to a website what it is.

## Why not just use a YubiKey

A YubiKey is excellent. This exists for two specific reasons.

**It is already with you.** A security key only protects you if you have it. A
key in a drawer at home is not protecting the laptop you took to a café.

**It has a screen.** This is the part a YubiKey cannot do. When a site asks for a
signature, your phone can show you the full domain and wait for you to decide. A
YubiKey blinks. The screen is the whole reason to keep keys on a phone: it is a
display the requesting machine cannot reach or draw over.

### How the security model compares

| | YubiKey | grunt |
| --- | --- | --- |
| **Key storage** | Discrete secure chip | Phone secure hardware: TEE, or StrongBox where present |
| **Key cannot be copied out** | Yes | Yes |
| **You approve each signature** | Physical touch | Fingerprint, or a deliberate double shake |
| **Approval checked by hardware** | Yes, a capacitive button | Fingerprint mode: yes. Shake mode: by the app |
| **Works with unmodified browsers and SSH** | Yes | Yes, via a virtual USB device |
| **Must be physically present** | The key must be plugged in | The phone must be reachable on your tailnet |
| **Standard identity shown to sites** | Vendor certificate | None; grunt reports an all-zero identifier |
| **Attack surface** | Firmware you cannot inspect | An app, a daemon, and your tailnet |
| **Cost** | ~$50 | Your phone |

### Where it is genuinely weaker

- **No vendor attestation.** Attestation is a signed statement telling a website
  what hardware the key is. grunt sends none, and reports an all-zero identifier
  where a YubiKey reports its model. Sites that check this (rare, mostly
  enterprise) cannot tell what the device is. It cannot pretend to be a YubiKey
  and does not try.
- **Shake mode is not hardware-verified.** A YubiKey's button is a physical
  circuit. In shake mode, *the app* decides whether a gesture happened, so
  malware inside the app's own process could in principle approve on its own.
  Fingerprint mode does not have this weakness: the secure hardware itself
  refuses to sign without a fresh authentication.
- **The tailnet is in the trust path.** The connection between laptop and phone
  is not certificate-pinned yet, so it relies on your tailnet being private.
  Anyone who gets onto that tailnet can reach the daemon.
- **The phone must be awake.** Android suspends backgrounded apps, so a killed
  app means no signatures until it is reopened.
- **Reinstalling the app loses your registrations.** Keys are created under one
  approval mode and cannot sign under another, so switching modes means
  registering again with every site.

### Where it is genuinely better

- **It is always with you.** The failure mode of a hardware key is that it is not
  in your bag.
- **You see the site at approval time.** The full domain, on a screen the laptop
  cannot draw on.
- **As many passkeys as your phone holds.** No second key to buy for a backup.
- **It is inspectable.** Every line of this is on your machine.

## What it looks like

<p align="center">
  <img src="docs/screenshots/approval.png" width="30%" alt="The approval screen: the site being signed in to, a warning that shake approval is app-checked, a countdown, and Deny/Approve">
  <img src="docs/screenshots/devices.png" width="30%" alt="Devices: where this phone is serving, and the saved laptop">
  <img src="docs/screenshots/settings.png" width="30%" alt="Settings: approval mode and window">
</p>

The approval screen is the one that matters. It names the site in full, states
plainly whether the key is hardware-bound or app-checked, and blocks until you
decide. The phone draws it, so the machine making the request cannot influence
what it says.

## Install

Two halves: the app on your phone, and the daemon on your laptop. The phone goes
first, because the laptop needs the address the phone is serving on.

### 1. The phone

Download the APK from the
[releases page](https://github.com/TanmayArya-1p/grunt/releases) and open it.
Android will warn about installing from an unknown source, which is expected for
anything not from the Play Store. **grunt is coming to F-Droid soon**; until
then, the release APK is the way to get it.

Or build it yourself:

```sh
cd gruntd
./gradlew :app:assembleDebug
adb install -r -d app/build/outputs/apk/debug/app-debug.apk
```

Open the app. It walks through the two things it needs (notifications, and
optionally a fingerprint), then starts listening. **Note the address under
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

It builds the daemon, installs it to `~/.local/bin`, grants access to the virtual
USB device at `/dev/uhid`, and logs everything to
`~/.local/state/grunt/install.log`.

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

**Log out and back in once** after installing, so the group permission on the
virtual device takes effect. Until then the daemon cannot open it.

Check it is visible to your tools:

```sh
./probe-discovery.sh     # can the system libraries see the device?
fido2-token -L           # lists it, if the above passed
```

#### Installer flags

| Flag | Effect |
| --- | --- |
| *(none)* | Asks whether to configure `sudo`, if the required PAM module is installed |
| `--sudo` | Configure `sudo` as well, without asking |
| `--no-sudo` | Only the virtual device. Browsers and ssh, no `sudo` |
| `--systemd` | Run the daemon as a user service that starts at login |
| `-y` | Take the defaults; do not prompt |
| `--uninstall` | Remove the daemon, the udev rule and the `sudo` line |

Re-running upgrades in place. It reuses the checkout and keeps your endpoint, so
it is safe to run again after a `git pull`.

### 4. `sudo` (optional)

Install `libpam-u2f` first. This is the login module that lets the machine ask
for a security-key tap at the `sudo` prompt:

```sh
sudo apt install libpam-u2f     # Debian, Ubuntu
sudo dnf install pam-u2f        # Fedora
```

Then:

```sh
bash install.sh --sudo
```

**Read [`docs/PAM-SUDO.md`](docs/PAM-SUDO.md) before you do this.** The script
keeps your password as a fallback, never writes the option that bypasses the
security key entirely, and refuses to run without a root shell already open, so a
mistake is recoverable rather than a lockout. It is still a change to
`/etc/pam.d/sudo`, and that file can lock you out of `sudo`, `su` **and login at
once**.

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

Nothing to configure. Chrome and Firefox both see the virtual device as a normal
security key and use it for passkeys automatically.

To try it, go to **[webauthn.io](https://webauthn.io/)**. It is the standard
testing ground for a new security key: type a username, register, then log in
again. You should see a request on your phone.

### With SSH

```sh
ssh-keygen -t ed25519-sk -f ~/.ssh/id_ed25519_sk
ssh-copy-id -i ~/.ssh/id_ed25519_sk.pub you@host
ssh -i ~/.ssh/id_ed25519_sk you@host
```

### With `sudo`

Setup is covered above; the short version is `bash install.sh --sudo`. Once it is
done, `sudo` accepts a phone approval **or** your password.

The password never goes away. The phone approval is configured to be optional, so
any failure falls through to the normal password check: a phone that is flat,
asleep, or off the tailnet costs you one attempt and then you type your password.

Two things this deliberately does not do:

- **It never enables the bypass option.** That option makes authentication
  *succeed* when the user is missing from the config, including when the config
  is malformed. It is a bypass, not a fallback, and carries
  [CVE-2020-24612](https://www.redhat.com/security/cve/cve-2020-24612).
- **It never makes the phone mandatory.** A phone is a network device with a
  battery, not a key in a drawer. If approvals were required rather than
  optional, anyone who blackholes the traffic would deny you `sudo` on your own
  machine, and a flat battery would lock you out.

An unreachable phone is detected in about a second rather than waiting out the
full 30-second transaction budget, which is what makes the fall-through actually
work. See [`docs/PAM-SUDO.md`](docs/PAM-SUDO.md) for the lockout rules and
recovery, and [`docs/U2F-ARCHITECTURE.md`](docs/U2F-ARCHITECTURE.md) for why an
older protocol version needed no separate code path.

If in doubt whether the system libraries can see the device at all:

```sh
./probe-discovery.sh
```

### Buying yourself an approval window

By default every signature needs a gesture. After one approval, further
signatures for the **same site** inside a window (15 minutes by default, set in
Settings) are not asked for again.

The window is wall-clock and per-site. Nothing extends it: not motion, not
location, not being at your desk. That is deliberate. A rule an attacker can keep
alive by supplying an input is not a gate, it is a delay. See
[Rejected designs](docs/design/PLAN.md#rejected-designs).

## Approval modes

Set in the app's Settings. They differ in **who verifies the gesture**, which
decides whether the key can be bound to hardware at all.

| Mode | Gesture | Checked by | Key bound to hardware | Works while locked |
| --- | --- | --- | --- | --- |
| **Fingerprint** | Fingerprint | The secure hardware | Yes | No |
| **Shake twice** | Double shake | The app | No | Yes |
| **None** | — | Nothing | No | Yes |

They cannot be mixed. A key created with `setUserAuthenticationRequired(true)`
refuses to sign without a fingerprint authorisation, and only Fingerprint mode
can produce one, so only Fingerprint mode gets hardware-bound keys. Choosing
Shake gives up that binding in exchange for working from the lock screen.

Use **Fingerprint** unless you have a reason not to.

## Honest gaps

Beyond the comparison above, a few things are worth stating plainly rather than
leaving for you to discover.

**The `sudo` path is written but has never been run.** The script is tested and
shellcheck-clean, and the code path is covered, but `libpam-u2f` is not installed
on the development machine, so nobody has actually run `sudo` through the phone.
Treat the `--sudo` path as reviewed, not proven.

**The connection is not certificate-pinned yet.** mTLS (mutual TLS, where both
ends verify each other's certificate) is planned but not implemented. Traffic
between the two ends is plaintext, protected only by being inside your tailnet.
Anything on that tailnet can reach the daemon.

**There is no vendor attestation**, as described above.

**Most phones have no StrongBox**, including the development device. Keys are
TEE-backed: hardware, non-exportable, but not a physically separate chip.

**Reinstalling loses your registrations.** Credentials created under one approval
mode cannot sign under another, so switching modes means re-registering with
every site.

**The app is not on F-Droid yet.** Metadata and the store listing are written and
in the repository; the submission has not been filed. See [`fdroid/`](fdroid/).

## Licence

Two programs, two licences, and the split is forced by one dependency:

| Component | Licence |
| --- | --- |
| `gruntd/` — the Android app | MIT |
| `grunt/` — the laptop daemon | AGPL-3.0 |

The app is MIT because it has no copyleft dependency: its whole tree is AndroidX
and gRPC, all Apache-2.0.

The daemon is AGPL-3.0 because it links `soft-fido2-transport`, which is
AGPL-3.0. That crate provides the virtual USB device and the framing, so there is
no way around it short of reimplementing both.

In practice this costs nothing: the daemon is built from source on the machine
that uses it and never redistributed, so the network clause is never triggered.
See [LICENSING.md](LICENSING.md) for the full reasoning.

The mascot is an original drawing.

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

The tree is `grunt/` for the laptop daemon (Rust), `gruntd/` for the phone app
(Kotlin), `proto/` for the message contract both sides compile, `udev/` for the
rule that grants access to the virtual device, and `docs/` for the design notes.
[`ARCHITECTURE.md`](ARCHITECTURE.md) describes what each component does.

The two scripts worth knowing about when something is wrong:

```sh
./probe-discovery.sh      # can the system see the device at all?
./setup-udev.sh --check   # is device access correctly in place?
```

Neither needs root and neither changes anything.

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

The last one verifies the signature and checks that the signed data names the
right website, so a pass means the whole path works. See
[docs/TESTING-WEBAUTHN.md](docs/TESTING-WEBAUTHN.md).
