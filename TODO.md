# Todo

## F-Droid

- [ ] Add an MIT licence for the app, or resolve the licence split. The project is
      AGPL-3.0 because of the `soft-fido2` dependency, which is fine for the
      daemon (never distributed) but is a real question for an F-Droid build,
      which *is* distribution. Decide whether the app can be MIT and the daemon
      AGPL, or whether F-Droid accepts AGPL.
- [ ] Read the F-Droid publishing guidelines end to end and check each criterion
      against this project. Notable ones to verify rather than assume:
      - no proprietary dependencies, and no Google Play Services
      - no tracking, no ads, no non-free network services by default
      - `F-Droid` metadata file (`metadata/<package>.yml`)
      - reproducible build, or a documented reason it is not
      - all dependencies buildable from source with the Android SDK only
      - `android:allowBackup`, `usesCleartextTraffic` and similar flags reviewed
- [ ] Check whether the gRPC/protobuf dependency chain is acceptable to F-Droid
      and whether it builds with their toolchain (they pin older AGP/Gradle).
- [ ] Confirm the app is useful without the non-free parts: grunt talks to a
      phone over a tailnet, which is a network dependency but not a service
      dependency. Should be fine, but it needs stating.
- [ ] Decide on an app ID that is stable and not tied to a personal domain.

## Loose ends from the design pass

- [ ] Persist the connection log. It is in-memory and cleared when the app is
      killed, which the log screen does not currently say.
- [ ] Promote requirement failures into Settings. The onboarding checklist is the
      only place the reasons are explained, and it is shown once.
- [ ] Show `AuthenticatorService.lastStatus` failures in full on the Devices tab.
      A 200-character exception is currently squeezed into a LabeledRow value.

## F-Droid submission (in progress)

Metadata is written. Remaining:

- [ ] **Capture store screenshots from the current app.** `docs/screenshots/*.png`
      predate the design pass: Devices now leads with "This phone" and Passkeys
      is a table, not cards. Shipping the old images would misrepresent the app
      on the store listing. Needs the phone connected and:
        adb shell am start -n dev.grunt.gruntd/.MainActivity
        adb exec-out screencap -p > fastlane/metadata/android/en-US/images/phoneScreenshots/N.png
- [ ] **Add a feature graphic** (`images/featureGraphic.png`, landscape). Without
      one, F-Droid hides the app from the Latest tab.
- [ ] **Tag `v0.1.0`** on the release commit. The metadata uses
      `UpdateCheckMode: Tags`, so auto-updates do not work until a tag exists.
- [ ] **Run `fdroid scanner` on a release APK.** The one risk the research could
      not close: gRPC/OkHttp/protobuf classes hitting F-Droid's SUSS database.
      A hit fails their CI build. Do this before filing the MR.
- [ ] Run the local dry-run: `fdroid readmeta`, `rewritemeta`, `checkupdates
      --allow-dirty`, `lint`, `build` in their buildserver container.
- [ ] Check whether `androidx.biometric:1.2.0-alpha05` has a stable release now,
      and move to it if so. No rule against alpha, but it removes an argument at
      zero cost.
- [ ] Decide on reproducible builds **before** the first release. Switching later
      forces every user to uninstall and reinstall, which for this app means
      losing their passkey registrations.
- [ ] Verify the app is older than 6 months in public, or prepare an answer.
      F-Droid's quality rules ask for 6 months of public development unless the
      app has users or the author maintains other F-Droid apps.
