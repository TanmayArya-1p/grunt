<!--
  The MR description for fdroiddata. Paste as-is.

  Written for a reviewer who has never seen this project and has a queue of
  submissions. The first paragraph says what it is; everything after it is what
  a reviewer would otherwise have to ask.
-->

## What this is

A passkey authenticator where the keys live on your phone.

The phone app holds FIDO2 credentials in the Android Keystore, backed by the
phone's TEE. A small Linux daemon presents a virtual FIDO2 USB device, so
browsers and SSH treat the phone as an ordinary security key. The daemon is a
dumb transport: it holds no keys and makes no decisions.

The point is that most people already own a hardware security key and do not
know it. A phone has a secure element that will not export key material, a
biometric sensor the platform trusts, and a screen the requesting machine cannot
draw over.

Repository: https://github.com/TanmayArya-1p/grunt
Site: https://grunt.onetincan.me

## Why this is not just another authenticator

Two things distinguish it, and both are worth a reviewer's attention.

**The keys are hardware-backed, not software.** In its default mode the app
creates credentials with `setUserAuthenticationRequired(true)`, which means the
Android Keystore refuses to produce a signature without a fresh biometric
authorisation. That check happens below the app. A compromised app cannot talk
its way around it, because the app never sees the key.

**The approval happens on a display the requesting machine cannot reach.** For a
web login, the phone shows the full domain and waits. This is the property a
YubiKey cannot have and the reason to keep keys on a phone rather than a laptop.

## The split repository

`gruntd/` is this app. `grunt/` is the Linux daemon.

This app is **MIT** and has no copyleft dependency; its dependencies are AndroidX
and gRPC, all Apache-2.0. The daemon is **AGPL-3.0** because it links
`soft-fido2-transport`, which is AGPL. Only the app is submitted here, and it
contains no daemon code. `LICENSING.md` in the repository has the full reasoning.

`subdir: gruntd` in the metadata reflects this.

## Anti-features: none apply

Stated explicitly because the design invites the question, and a reviewer should
not have to dig.

**Not `NonFreeNet` or `TetheredNet`.** The app communicates with a daemon the
user runs on their own hardware. The daemon address is configurable on the app's
Devices screen, so there is no dependency on any particular service. Tailscale is
one convenient way for the two ends to reach each other; any WireGuard mesh, or a
plain LAN, works identically.

**Not `Tracking`.** No analytics, no crash reporting, no update checks, no ads,
no Firebase, no Google Play Services. The app makes no outbound network
connections at all: it listens, and the laptop dials it.

**Not `KnownVuln`.** `fdroid scanner` was run against the release APK and exits
0.

## The cleartext traffic finding

The `check apk` job will report plaintext traffic, and it is expected.

The app speaks plaintext gRPC over HTTP/2 without TLS. Two things are worth
knowing. The transport is designed to run inside a WireGuard tunnel, so TLS would
be a second layer over an already-encrypted link. And the app is the *server*
side, so `android:usesCleartextTraffic` does not apply to it at all: that flag
governs outgoing client requests, and the app makes none. The daemon is what
dials, and it is a desktop program outside this submission.

mTLS is on the roadmap. It is not a precondition for the app being useful.

## Checks run

Against the release APK built from the tagged commit:

```
fdroid lint me.onetincan.grunt          # no findings
fdroid rewritemeta me.onetincan.grunt   # no diff
fdroid scanner --exit-code <apk>        # exit 0
```

The metadata is in `rewritemeta` canonical form, so it needs no reformatting.

## Nothing proprietary

The app builds from source with the Android SDK alone. No prebuilt binaries are
vendored: `protoc` and the gRPC codegen plugins are resolved from Maven Central
by the Gradle protobuf plugin. There is no NDK code.

## Comments welcome

Happy to answer anything, and to make changes if something here is wrong or
unclear.
