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
