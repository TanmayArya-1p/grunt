# gruntd — the phone-side authenticator

The Android app that holds the keys and asks for approval. Speaks CTAP2 to
`grunt` on the laptop over gRPC (see `../proto/grunt.proto`).

## Status

**The CTAP2 core is implemented and tested; the app has never been built into an
APK.** There is no Android SDK on the development machine, so nothing here has
been compiled by Gradle, installed, or run on a device.

What *is* verified, on a plain JVM with a standalone Kotlin compiler:

```sh
./verify-kotlin.sh /tmp/opencode/kotlinc-dist     # 53 tests
```

That compiles the Android-free half and runs the tests in `app/src/test/`. It
needs no SDK, no Gradle and no device.

| File | Compiled? | Notes |
| --- | --- | --- |
| `Cbor.kt` | yes | canonical CBOR; byte-identical to the Rust encoder |
| `Ctap2Core.kt` | yes | dispatch + `getInfo`; other commands refuse |
| `CredentialCodec.kt` | yes | credential file plaintext format |
| `CredentialStore.kt` | yes | credential model + atomic file writes |
| `PayloadCipher.kt` | yes | AES-256-GCM sealing, header as AAD |
| `EncryptedFileCredentialStore.kt` | yes | the store itself |
| `CredentialKeys.kt` | yes | interface only |
| `ApprovalGate.kt` | yes | interface only |
| `StrongBoxKeys.kt` | **no** | imports `android.security.keystore` |
| `GruntTransportService.kt` | **no** | needs the generated gRPC stubs |
| `MainActivity.kt` | **no** | needs Android + Compose |

## Credential storage

One encrypted file at `filesDir/credentials.bin`. Format and key management are
specified in `../INTERFACES.md` under "Credential storage"; the short version:

- AES-256-GCM, random 12-byte nonce per write, header bound as associated data.
- The file key is a Keystore key created with `setUserAuthenticationRequired(false)`.
  That is deliberate: listing credentials must not need a fingerprint. The
  biometric gate is on the *signing* key, not on the file key.
- Writes go to a temp file, are fsynced, and are renamed into place.
- A file that fails to decrypt raises; it is never treated as empty, because
  that would let one bad read destroy every credential on the next write.

## Building

Needs three things that are not on the development machine by default:

1. **JDK 17 or 21.** JDK 25 is the default on PATH and AGP 8.5 rejects it.
   ```sh
   export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
   ```
2. **Android SDK** with `platforms;android-35` and `build-tools;35.0.0`.
   Install Android Studio, or the command-line tools and accept the licences:
   ```sh
   sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
   ```
   Then set `sdk.dir` in `local.properties` (git-ignored) or export
   `ANDROID_HOME`.
3. **Gradle 8.9**, or let `gradle wrapper` generate the wrapper jar.

Then:

```sh
./gradlew :app:testDebugUnitTest     # JVM tests
./gradlew :app:assembleDebug         # the APK
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Toolchain notes

- **Gradle 8.9 with AGP 8.5.2.** Older Gradle will not load the AGP, and the
  apt `gradle` package is 4.4.1, which is far too old.
- **Kotlin 2.0.21.** The Compose compiler is a Kotlin plugin from 2.0 onward,
  which is why `org.jetbrains.kotlin.plugin.compose` is applied rather than
  setting `composeOptions.kotlinCompilerExtensionVersion`.
- **`protobuf-kotlin-lite`.** The proto is compiled with the lite runtime to
  avoid pulling the reflection and descriptor machinery onto the phone.
