# Roadmap

Open work, in rough priority order. Nothing here is a promise; this is a personal
project and the list is mostly so that decisions do not have to be re-derived.

## Before releasing

**Test the `sudo` path for real.** The script and the code are done and covered,
but `libpam-u2f` has never been installed on the development machine, so no one
has actually run `sudo` through the phone. Reviewed is not proven.

**Decide on reproducible builds, before the first release.** F-Droid does not
require them, but switching later is not really possible: Android will not update
an app signed with a different key, so every existing user has to uninstall and
reinstall, which for this app means losing their passkey registrations. It is the
cheap case for a pure Kotlin app, so decide now rather than after.

**Run F-Droid's scanner on a release APK.** The one risk the inclusion research
could not close. If any gRPC, OkHttp or protobuf class matches their SUSS
database, their CI build fails and the submission is rejected. Everything else in
their requirements has been checked against their live docs.

## F-Droid submission

Metadata and the store listing are written and in `fdroid/` and `fastlane/`. To
finish:

- [ ] Capture store screenshots from the current app. The images in
      `docs/screenshots/` predate the design pass, so they show a Devices screen
      and a Passkeys list that no longer exist.
- [ ] Run the local dry run: `fdroid readmeta`, `rewritemeta`,
      `checkupdates --allow-dirty`, `lint`, `build` in their buildserver image.
- [ ] Check whether `androidx.biometric` has a stable release, and move off
      `1.2.0-alpha05` if so. No rule against alpha dependencies, but it removes
      an argument at no cost.
- [ ] The inclusion policy asks for six months of public development unless the
      app has users or the author maintains other F-Droid apps. Have an answer
      ready.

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

These are documented in the README's status section and are deliberate rather
than pending:

- No mTLS. The transport is plaintext inside the tailnet.
- No vendor attestation. The AAGUID is all-zero.
- No StrongBox on most devices, including the development one. Keys are
  TEE-backed.
- No CTAP1/U2F. A client that sends a U2F APDU gets an honest refusal, not
  support.
