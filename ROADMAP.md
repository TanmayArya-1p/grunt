# Roadmap

Open work, in rough priority order. Nothing here is a promise; this is a personal
project and the list is mostly so that decisions do not have to be re-derived.

## Before releasing

**Decide on reproducible builds and a signing key, before the first release.**
Android will not update an app signed with a different key, so switching later
means every existing user uninstalls and reinstalls, which for this app means
losing their passkey registrations. It is the cheap case for a pure Kotlin app.
Decide now rather than after.

## F-Droid: decided against

Investigated and dropped. Their inclusion policy asks for six months of public
development, and this project is newer than that.

The submission was prepared and passes their tooling: `fdroid lint` and
`fdroid rewritemeta` are clean, and `fdroid scanner` exits 0 on the release APK,
meaning no gRPC, OkHttp or protobuf class matches their non-free signature
database. All of it is archived under
[`docs/design/fdroid/`](docs/design/fdroid/), with a `check.sh` that re-runs the
three gates if this is ever revisited.

What is worth keeping regardless of the decision:

- `fastlane/metadata/android/en-US/` is the standard Android store listing
  format. It works for Play, Obtainium and F-Droid alike, and the app should
  have it either way.
- The application ID was changed to `me.onetincan.grunt` so it stems from a
  domain the project owns. That is a general good, not an F-Droid requirement.

## App

**Show service failures in full.** `AuthenticatorService.lastStatus` can carry a
200-character exception, and it is currently squeezed into a label/value row on
the Settings screen where most of it is unreadable. A failure should be first
class on the Devices tab, with the message shown in full and a restart action.

**Surface permission problems after onboarding.** The onboarding checklist
explains *why* each permission is needed, and it is shown once. If notification
permission is revoked six months later, the app silently stops seeing requests
and the header keeps saying "Listening". The same rows belong in Settings.

**Approval cache is in memory.** It resets when the app is killed, which is
arguably correct but is not stated anywhere in the UI.

## Known gaps

These are deliberate rather than pending:

- No `sudo` integration. Built, then removed. See
  [`docs/design/PAM-CONSIDERED.md`](docs/design/PAM-CONSIDERED.md).
- No mTLS. The transport is plaintext inside the tailnet.
- No vendor attestation. The AAGUID is all-zero.
- No StrongBox on most devices, including the development one. Keys are
  TEE-backed.
- No CTAP1/U2F. A client that sends a U2F APDU gets an honest refusal, not
  support.
