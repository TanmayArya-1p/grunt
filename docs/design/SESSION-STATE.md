# grunt — session state

> **Archived working notes.** This was the session handoff while the project was
> being built, and it is kept for the record rather than as a guide. It claims
> to be newer than the other docs and that is no longer true: the build has
> moved on, filenames have changed, and some of what is described as pending is
> done.
>
> For current information see [`../../README.md`](../../README.md) and
> [`../TROUBLESHOOTING.md`](../TROUBLESHOOTING.md). The durable findings from
> this file were extracted into the troubleshooting guide; the play-by-play is
> history.

Handoff for the next session. Read this first, then `PLAN.md`,
`ARCHITECTURE.md`, and `INTERFACES.md`. Where this file and those disagree,
this file is newer.

Project name is **grunt**. Rename policy, applied this session: every component
is a grunt, the phone daemon is `gruntd`, the laptop binary is `grunt`.

## Status: build-order steps 1, 2 and 3 are DONE and VERIFIED

The device runs, registers, is enumerated by libfido2, and completes a CTAP2
`authenticatorGetInfo` round trip. Raw evidence, 2026-12-31:

```
$ pgrep -af target/debug/grunt
363614 ./grunt/target/debug/grunt

$ ls -l /dev/hidraw1
crw-rw----+ 1 root uhid 240, 1 ... /dev/hidraw1

$ grep HID_ID /sys/class/hidraw/hidraw1/device/uevent
HID_ID=0003:00001209:0000F1D0
HID_NAME=grunt

$ udevadm info /dev/hidraw1 | grep ID_FIDO
E: ID_FIDO_TOKEN=1

$ fido2-token -L
/dev/hidraw1: vendor=0x1209, product=0xf1d0 ( grunt)
```

Manual CTAPHID probe (INIT then CTAPHID_MSG/getInfo) returned:

```
INIT ok, allocated CID = 0x00000004
CTAPHID_INIT response: nonce echoed, protocol 0x02, CAPS = 0x04 (CBOR)
getInfo: CTAP2 status 0x00 (success), CBOR map(3):
  "versions": ["FIDO_2_0"], "aaguid": 16 zero bytes, "options": {}
```

### Chrome reached the device for real (2026-12-31)

From `chrome://device-log`, on the user's own Chrome, mid-`MakeCredential`:

```
HIDUser HID device detected: vendorId=4617, productId=61904, name='grunt',
  serial='virtual-fido-001',
  deviceIds=['/sys/devices/virtual/misc/uhid/0003:1209:F1D0.0007/hidraw/hidraw1']
FIDODebug Sending CTAP2 AuthenticatorGetInfo request to authenticator.
```

`vendorId=4617` = `0x1209`, `productId=61904` = `0xF1D0`. **This closes the
project's original number-one risk.** Chrome enumerated the virtual `uhid`
device and sent CTAP2 to it.

The one real failure in that run was our canonical-CBOR bug, now fixed (see
below).

### Chrome-acceptance verified at the wire level (fixed build)

A full simulated Chrome sequence — INIT, `getInfo`, then a fragmented
101-byte `makeCredential` — against the live daemon:

```
Step 1  CTAPHID_INIT      -> CID 0x00000002, caps 0x04 (CBOR)
Step 2  getInfo           -> CTAP2 status 0x00
                             keys ['aaguid','options','versions'] canonical ✓
Step 3  makeCredential    -> CTAPHID_ERROR frame (0x7f)   <- expected, stub
        fragmentation     -> 101-byte request split over 2 HID packets, reassembled
```

So: the HID path, the framing, multi-packet reassembly and `getInfo` all work.
Only the phone side is missing.

### The canonical-CBOR bug (found by Chrome, fixed)

Chrome rejected the first `getInfo` with:

```
CBOR parse error from GetInfo response 'Map keys must be strictly monotonically
increasing based on byte length and then by byte-wise lexical order.'
raw message 00A3 6876657273696F6E73 ... 66 616167756964 ... 67 6F7074696F6E73
```

CTAP2 mandates **canonical CBOR**: sort map keys by encoded length first, then
byte-wise lexically. The stub had them as `versions`(8), `aaguid`(6),
`options`(7). Correct order is `aaguid`(6), `options`(7), `versions`(8).

Fixed in `grunt/src/phone.rs`, pinned by the `get_info_keys_are_canonical`
test, and re-verified on the wire. The failure cascade it caused in the log
(`The device only supports the U2F protocol`, `Ignoring status 1`) was a
symptom of the same thing, not separate bugs.

### `fido2-token -I` prints `caps: 0x00 (nowink, nocbor, msg)` — this is NOT a bug

Chased this to the bottom, because it looks alarming. It is **libfido2
behaviour on any plain HID token**, including a real YubiKey.

- `fido2-token`'s `caps:` line is `fido_dev_flags(dev)`, which returns
  `dev->attr.flags` (`src/dev.c:511`). That is a **client-side hint**, not the
  CTAPHID INIT capability byte.
- The INIT caps byte is a *different* field. Our device returns `0x04` (CBOR),
  confirmed on the wire above, which is what `fido_dev_is_fido2()` reads.
- `attr.flags` is only populated once libfido2 has probed for CTAP2, which
  `fido2-token -I` does before that point, so it reads 0.
- `msg` (not `nomsg`) in that line confirms the CTAPHID message path is in use.

Do not "fix" this. It is a red herring, and it cost an hour to prove.

## The module is the thing that was missing (resolved)

`setup-udev.sh` now loads the `uhid` module. The earlier failure
(`Failed to open the device 'uhid': Invalid`) came from a bad
`udevadm trigger --name-match=uhid`, and fixing it revealed the real problem:
**the `uhid` module was never loaded.** An earlier note in this file claimed
"`modprobe uhid` is not needed" — that was wrong. Verified facts:

- `uhid` is a **loadable module** (`/lib/modules/7.0.0-56-generic/kernel/
  drivers/hid/uhid.ko.zst`), not in `modules.builtin`.
- It was not loaded, so `/sys/class/misc/uhid/` did not exist and
  `udevadm info /dev/uhid` said *"Unknown device: No such device"*.
- The `/dev/uhid` node was **stale** from an earlier boot. Its ownership never
  changed no matter how often the rule reloaded: no live device to apply it to.

The script now runs `modprobe uhid`, persists it via
`/etc/modules-load.d/uhid.conf`, and reports the resulting group/mode instead
of assuming success.

**General lesson: check `/sys/class/misc/uhid` exists before trusting
`/dev/uhid`.** A device node alone proves nothing.


## The central risk is RESOLVED — Chrome does see `uhid` devices on Linux

The previous session's number-one worry was wrong, and it was cheap to settle.
Read the details in `INTERFACES.md`. The short version:

- Chrome watches the **`hidraw`** subsystem through libudev and reads `HID_ID`
  from the parent HID device. It never filters on transport. A `uhid` device
  appears as an ordinary `/dev/hidrawN`, so Chrome sees it.
- The scare came from a real bug, but it is a **snap/AppArmor** bug: a confined
  browser is denied the `/run/udev/data/+hid:*` read and then "finds nothing".
  A normal `google-chrome-stable` is not confined and is unaffected.
- The rule that a `uhid` device would never be enumerated because "Chrome does
  libusb" is **false** for modern Chrome. It is true of some other software
  (IB Gateway's embedded Chromium is the documented case), not of Chrome.

So the make-or-break test is now just worth *running*, not worth *fearing*.

## Latent bug found and fixed: the udev rule never matched

The old rule matched `ATTRS{idVendor}=="1209"`. **That never matches a `uhid`
device**, because `uhid` devices live under `/sys/devices/virtual/` — they are
not USB devices, so the USB attribute walk finds nothing and the rule silently
does nothing. The rule is now `udev/90-grunt.rules`:

```
KERNEL=="uhid",                        GROUP="uhid", MODE="0660"
KERNELS=="0003:1209:F1D0.*", SUBSYSTEM=="hidraw", GROUP="uhid", MODE="0660"
```

Verified with `udevadm verify` (passes once the `uhid` group exists; the only
complaint today is that the group is not created yet, which the installer does).

Operational note: the hidraw rule applies to nodes created **after** it loads,
so restart the daemon after installing the rule.

## What exists on disk

```
phone-passkey/
├── PLAN.md, ARCHITECTURE.md     # the design
├── INTERFACES.md                # frozen interfaces + the risk writeup (NEW)
├── SESSION-STATE.md             # this file
├── setup-udev.sh                # installs the rule + uhid group (needs root)
├── udev/90-grunt.rules          # renamed from 50-virt-fido.rules
├── proto/
│   ├── grunt.proto              # the wire contract (NEW)
│   └── README.md
├── gruntd/                      # phone app skeleton, Kotlin (NEW, not built)
│   └── app/src/main/kotlin/dev/grunt/gruntd/{Ctap2Core,GruntTransportService,StrongBoxKeys,MainActivity}.kt
└── grunt/                       # the laptop crate (renamed from virt-fido/)
    ├── Cargo.toml               # package/binary `grunt`
    └── src/{main.rs,lib.rs,phone.rs}
```

`src/hid.rs` and `src/uhid.rs` were **deleted** — `soft-fido2-transport`
replaces them.

## Library decision: settled, adopted

`soft-fido2` / `soft-fido2-transport` v0.22.3 (AGPL-3.0, released 6 days before
this note). We now use its UHID device and CTAPHID framing directly.

**Three defects found in its uhid module; read `INTERFACES.md` before
upgrading.** The one that matters: its event-type constants are wrong
(`UHID_OPEN=2, UHID_START=4`; the kernel has `UHID_START=2, UHID_OPEN=4`). It
works only because it accepts either value as "ready". Worth filing upstream.

**Its default VID/PID are `0x15d9`/`0x0a37`, not ours.** We call
`create_fido_device_with_ids(Some("grunt"), Some(0x1209), Some(0xF1D0), None)`
explicitly. If that ever changes, the udev rule silently stops matching and the
device becomes invisible. The IDs are an interface.

**AGPL note:** grunt is personal and never distributed, so network copyleft is
not triggered. Revisit if it ever ships.

## The seam, now real

`soft-fido2-transport` handles `INIT`/`PING`/`WINK`/`CANCEL` internally and
calls `CommandHandler::handle_command(cmd, data)` for `Cbor`/`Msg`. That trait
is our seam. `grunt/src/phone.rs` defines:

```rust
pub trait Phone {
    fn transact(&mut self, transaction_id: u64, cbor: &[u8]) -> Result<Vec<u8>, PhoneError>;
    fn cancel(&mut self, transaction_id: u64);
}
```

Two implementations: `StubPhone` (exists, answers only `authenticatorGetInfo`,
fails closed on everything else) and `GrpcPhone` (step 3, does not exist yet).
`main.rs` records the CTAPHID CID from each packet and passes it as the
transaction id, so the gRPC layer has what it needs when it lands.

## The app runs on the phone (2027-01-01)

Installed and launched. Verified, not assumed:

```
$ adb install -r app/build/outputs/apk/debug/app-debug.apk
Success                          # needed -d; see below

$ adb shell dumpsys package dev.grunt.gruntd | grep version
versionCode=1 minSdk=30 targetSdk=35
versionName=0.1.0

$ adb shell pidof dev.grunt.gruntd
19630                            # running

$ adb shell uiautomator dump ... | grep text=
text="gruntd"                    # rendering MainActivity's placeholder
```

No crash in `logcat -b crash`. The window rendered at 1080x2392 and holds
focus. **This is the skeleton only**: `MainActivity` shows the word "gruntd",
nothing else. It does not accept connections yet.

### Install gotcha

`adb install -r` failed with `INSTALL_FAILED_VERIFICATION_FAILURE`. That is Play
Protect refusing a debug-signed sideload, not a problem with the APK.
`adb install -r -d` succeeded. Worth remembering for reinstalls.

### ARCHITECTURE.md open question 2 is ANSWERED: the phone is on the tailnet

The phone has a working Tailscale interface, and the two devices already talk:

```
phone (roci)    100.101.179.78   tun0
laptop (victus) 100.108.177.46

$ tailscale status
100.101.179.78  roci   tanmayarya2018@  android  active; direct [2401:...]:50553

$ ping -c 2 100.101.179.78
2 packets transmitted, 2 received, 0% packet loss
rtt min/avg/max/mdev = 75.7/110.5/145.2/34.8 ms

$ tailscale ping --c 2 100.101.179.78
pong from roci via [2401:4900:c9af:7084:5ba8:4033:a33d:a699]:50553 in 53ms
```

So `gruntd` can bind a listener on `100.101.179.78` and `grunt` can reach it
directly, over IPv6, with no relay. No `tsnet` embedding is needed. The earlier
worry about needing a pinnable certificate is the only part left, and mTLS is a
later step regardless.

**Proven with a real listener**, not just a ping. A `toybox nc -L` listener on
the phone:

```
phone:  tcp6  [::]:50051   LISTEN
laptop: Connection to 100.101.179.78 50051 port [tcp/*] succeeded!
```

That is the exact path `gruntd` will use. Note the listener binds `[::]` (IPv6)
and the tailnet carries it; the laptop reaches it over IPv6 with no relay.

### The phone has no StrongBox (re-confirmed on device)

`pm list features` reports **0** strongbox features, matching the earlier
finding. `primaryCpuAbi=arm64-v8a`. The TEE-backed path in `StrongBoxKeys` is
the one that will actually run.

## Step 4 (phone app) — APK builds, 87 tests pass under Gradle

**The toolchain is set up and the app builds.** No sudo was needed:

| Tool | Where |
| --- | --- |
| Gradle 8.9 | `/tmp/opencode/gradle-dist/gradle-8.9` |
| Android SDK | `~/android-sdk` (cmdline-tools, platform-tools, platforms;android-35, build-tools;35.0.0) |
| JDK 21 | `/usr/lib/jvm/java-21-openjdk-amd64` |
| Kotlin standalone | `/tmp/opencode/kotlinc-dist` (for the no-Gradle checks) |

```sh
cd gruntd
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=$HOME/android-sdk
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
/tmp/opencode/gradle-dist/gradle-8.9/bin/gradle :app:assembleDebug :app:testDebugUnitTest
```

Produces `app/build/outputs/apk/debug/app-debug.apk` (~40 MB) and 87 passing
tests. **Not yet installed**: the phone was disconnected when the build
finished. `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

### Five build bugs found by actually running it

None of these were visible by reading the files.

1. **`proto.srcDir` was not valid Kotlin DSL.** The protobuf plugin adds `proto`
   to Android source sets at runtime, so there is no typed accessor;
   `withGroovyBuilder` is required.
2. **The path depth was wrong.** `project.file("../proto")` resolves to
   `gruntd/proto`, which does not exist. It is `../../proto`. The failure mode is
   nasty: `generateProto` becomes **NO-SOURCE rather than an error**, so the
   build "succeeds" with no gRPC stubs at all.
3. **My first fix for (1) closed the `android` block early**, which made the
   nested `plugins` inside `protobuf` look like a second top-level `plugins`
   block. Gradle rejected the whole script.
4. **`option("lite")` is incompatible with `protoc-gen-grpc-java`.** The
   generated service base class calls `getDescriptor()` and implements
   `BindableService`, neither of which exists in the lite runtime. Switched to
   the full protobuf runtime.
5. **IPv6 is broken on this machine.** DNS returns IPv6 for Maven Central and
   dl.google.com, and there is an IPv6 default route that does not work, so the
   JVM fails with "Network is unreachable" while `curl` succeeds via IPv4.
   Fixed with `-Djava.net.preferIPv4Stack=true`, and **it must be on the forked
   JVM too**, not just the launcher (`JAVA_TOOL_OPTIONS`), or `aapt2` resolution
   still fails.

### A false green, caught and fixed

The test files originally used a locally-declared `@Test`. Gradle discovered
nothing and `testDebugUnitTest` **passed with zero tests run**. Switched to
JUnit 4's annotation and added `junit:junit:4.13.2`.

Both paths now run the same 87 tests:

```sh
./verify-kotlin.sh /tmp/opencode/kotlinc-dist   # ALL 87 PASSED (no Gradle)
gradle :app:testDebugUnitTest                    # tests=87 failures=0
```

The standalone harness needs `junit.jar` and `hamcrest.jar` in `/tmp/opencode`
for the annotation to resolve; it does not use JUnit to run anything.

### CTAP2 commands implemented

`makeCredential`, `getAssertion` and `reset` are no longer stubs.

| File | Role |
| --- | --- |
| `Ctap2Messages.kt` | parse requests, encode responses, CTAP2 field numbers |
| `AuthenticatorData.kt` | the signed structure: `rpIdHash`, flags, counter, attested credential data |

`handle()` now catches `Ctap2Messages.ParseException`. **This was a real bug**: a
malformed request threw out of `handle()` and would have hung the transport,
because the CTAPHID layer has nothing to send when the handler throws.

### Known incomplete: the COSE public key

`makeCredential` needs the COSE-encoded public key for attested credential data,
and `CredentialKeys` deliberately exposes no key material, so there is no way to
read it back. `Ctap2Core.ECDSA_COSE_PUBLIC_KEY_PLACEHOLDER` is a stand-in that
**will produce an invalid attestation until the interface gains a
`publicKey(alias)` method**. Marked as such in the code.

### Still not done

- The APK has never run on the phone (disconnected at install time).
- `GruntTransportService` has no gRPC binding yet, so even installed, the app
  cannot accept a request from the laptop.
- `StrongBoxKeys` has never run against a real Keystore.

## Current work: the gRPC binding and real attestation (2027-01-01)

Two pieces, dispatched in parallel against frozen interfaces in
`INTERFACES.md` → "The gRPC binding — FROZEN 2027-01-01":

- **A**: rewrite `GruntTransportService.kt` to extend
  `GruntTransportProtoGrpcKt.GruntTransportCoroutineImplBase`, with keepalives,
  cancel, and the 8 KB caps. Deletes the local `Frame`/`FrameType` mirrors.
- **B**: add `CredentialKeys.publicKey(alias): CoseKey` and a canonical
  COSE_Key encoder, so `makeCredential` produces a real attestation instead of
  the empty placeholder.

Done by me in parallel: `MainActivity.kt` now starts the gRPC server on launch,
binds port 50051, and shows the tailnet address and credential count.

**Verified while waiting:** `grpc-okhttp` ships a real `OkHttpServerProvider`,
so `ServerBuilder.forPort()` works on Android with the existing dependency. No
netty needed.

**The status line is deliberately honest.** It prints
`approval gate: DENY-ALL (not wired to biometrics yet)` and says nothing can be
signed, because that is true: `DenyAllApprovalGate` is what `MainActivity`
wires up until the biometric prompt exists. Do not "fix" this by wiring an
approving gate.

### The laptop is ready for a real phone

```
$ GRUNT_PHONE_ENDPOINT=http://100.101.179.78:50051 ./target/debug/grunt
grunt: phone transport: gRPC -> http://100.101.179.78:50051
grunt: registering virtual FIDO HID device "grunt" (vid=0x1209 pid=0xf1d0)
```

It constructs the client and only stops at `/dev/uhid`, which needs sudo. So
once the phone serves, the two ends are one command apart.

## Step 4 (phone app) — earlier notes

The CTAP2 core is **Kotlin on the phone** (decided). The Android-free half is
**compiled and tested for real** with a standalone Kotlin compiler; the Android
half (`StrongBoxKeys`, `MainActivity`) cannot be compiled here.

### Verification: 42 tests pass on the JVM

```sh
cd gruntd && ./verify-kotlin.sh /tmp/opencode/kotlinc-dist
# ALL 42 PASSED
```

`verify-kotlin.sh` compiles `Cbor.kt`, `Ctap2Core.kt`, `CredentialKeys.kt` and
`ApprovalGate.kt` with a standalone `kotlinc` (Kotlin 2.1.0 on JDK 21) and runs
`tests/Verify.kt`. **No Android SDK, no Gradle, no device.** This is the fast
check; the Gradle tests are the real ones once a toolchain exists.

The compiler is downloaded to `/tmp/opencode/kotlinc-dist` (86 MB, not in the
repo). Re-fetch from
`https://github.com/JetBrains/kotlin/releases/download/v2.1.0/kotlin-compiler-2.1.0.zip`.
**JDK 21 is required**; `/usr/lib/jvm/java-21-openjdk-amd64` exists on this
machine. JDK 25 is the default on PATH and does not work.

### The compiler found three real bugs inspection could not

1. **`Map.sortedEntries` did not compile at all.** `compareBy` with a
   `List<Byte>` selector fails: `List` is not `Comparable`. Worse, Kotlin's
   `Byte` is *signed*, so even a working byte comparison would have sorted
   `0x80` before `0x00` — a non-canonical order Chrome rejects. Replaced with an
   explicit `IntArray` comparison on `0..255`.
2. **`readBytes(arg)` type errors** — `arg` is `Long`, the parameter `Int`.
3. **`CredentialKeys` depended on `StrongBoxKeys`**, which imports Android, so
   the interface could not compile off-device. Moved `CredentialKey`,
   `KeyBacking` and `NoSecureHardwareException` into `CredentialKeys.kt` as
   plain data.

### And it found four wrong test expectations of mine

`Text("IDO")` is `0x63` (3 bytes, not 4). `NInt(Long.MIN_VALUE)` is
`3b7fffffff...` — there is no overflow, because `-1 - (-2^63)` is `2^63-1`.
The status `0x2B` encodes as **two bytes** (`0x18 0x2B`) since 43 ≥ 24. And
`getInfo` has **four** keys, not three, because `maxMsgSize` was added.

I had also "fixed" a non-existent integer overflow earlier in the session. The
compiler is the reason that is now settled rather than argued.

### Cross-checked against the Rust side

The Kotlin `getInfo` output was decoded by an independent Rust CBOR parser
(`examples/_compat.rs`, since removed):

```
CTAP2 status: 0x00, 91 bytes
top-level keys (wire order): ["aaguid", "options", "versions", "maxMsgSize"]  canonical: YES
options keys   (wire order): ["rk", "up", "uv", "clientPin"]                  canonical: YES
```

The nested `options` map is checked too, since that is where a canonical bug
would hide. Both are canonical, so Chrome will parse this.

### The phone is a OnePlus CPH2717 with NO StrongBox

Probed over adb. See `INTERFACES.md` → "DEVICE REALITY CHECK". Consequences:

- `setIsStrongBoxBacked(true)` is now a *preference*, attempted then falling back
  to the TEE. Forcing it would fail on the only target device.
- The ~16-key ceiling worry is **moot**, so the HKDF master-key workaround is
  **not needed**. Two long-standing open questions are closed by this.
- R1's wording ("StrongBox") is now wrong; the intent ("key never leaves the
  phone") still holds. See `PLAN.md`.

### What exists now

```
gruntd/
├── verify-kotlin.sh          # compile + run the Android-free tests, no Gradle
├── tests/Verify.kt           # plain main() runner, 42 cases
├── build.gradle.kts          # fixed: Kotlin 2.0.21, Compose plugin, JDK note
├── gradle.properties         # JDK 17/21 required; 25 will not work
├── app/build.gradle.kts      # fixed: proto srcDir was wrong, test wiring added
└── app/src/
    ├── main/kotlin/dev/grunt/gruntd/
    │   ├── Cbor.kt                # canonical CBOR — COMPILES, TESTED
    │   ├── Ctap2Core.kt           # dispatch + getInfo — COMPILES, TESTED
    │   ├── CredentialKeys.kt      # interface — COMPILES
    │   ├── ApprovalGate.kt        # the R2 choke point — COMPILES
    │   ├── StrongBoxKeys.kt       # Keystore; NOT compiled (needs Android)
    │   ├── GruntTransportService.kt  # gRPC framing; NOT compiled
    │   └── MainActivity.kt        # NOT compiled
    └── test/kotlin/dev/grunt/gruntd/
        ├── CborTest.kt            # 18 Gradle/JUnit tests
        └── Ctap2CoreTest.kt       # 11 Gradle/JUnit tests
```

### Still not verified — do not claim otherwise

- `StrongBoxKeys.kt` has never run against a real Keystore.
- No APK exists; the Gradle files have never been resolved.
- `GruntTransportService` has no gRPC binding (needs generated stubs).

### Credential storage — encrypted file, DECIDED and BUILT

The user chose encrypted file storage over Room. Implemented and tested:

| File | Role |
| --- | --- |
| `CredentialStore.kt` | model + `AtomicFileStore` (temp, fsync, rename) |
| `CredentialCodec.kt` | the plaintext format, canonical CBOR |
| `PayloadCipher.kt` | AES-256-GCM, header as AAD, strict header validation |
| `EncryptedFileCredentialStore.kt` | the store; locked read-modify-write |

Design and rationale are in `INTERFACES.md` → "Credential storage". The
security-relevant choice: **the file key does not require biometric auth**
(listing credentials must not need a fingerprint), while the **signing** key
does. The gate is on the signature, not on the file.

Storage tests cover the failure modes that lose data: a flipped ciphertext byte,
an edited header, a truncated file, a wrong key, and a stale `.tmp` file are all
detected rather than silently accepted. A file that fails to decrypt raises; it
is never treated as empty, because that would let one bad read destroy every
credential on the next write.

### CTAP2 commands are now implemented (2026-12-31)

`makeCredential`, `getAssertion` and `reset` are no longer stubs. `getInfo` was
already done. New files:

| File | Role |
| --- | --- |
| `Ctap2Messages.kt` | parse requests, encode responses, CTAP2 field numbers |
| `AuthenticatorData.kt` | the signed structure, `rpIdHash`, flags, counter, attested credential data |

`handle()` now catches `Ctap2Messages.ParseException` and converts it to a CTAP2
status. **This was a real bug**: a malformed request threw out of `handle()` and
would have hung the transport, because the CTAPHID layer has nothing to send
when the handler throws.

### Needs a device to finish

The remaining work in `makeCredential` is the COSE-encoded public key for
attested credential data. `CredentialKeys` deliberately exposes no key material,
so it has no way to read back the public key. The interface needs a
`publicKey(alias)` method, and the placeholder in
`Ctap2Core.ECDSA_COSE_PUBLIC_KEY_PLACEHOLDER` is a stand-in that **will produce
an invalid attestation until it is filled in**. It is marked as such in the code.

### Verification: 87 tests pass

```sh
cd gruntd && ./verify-kotlin.sh /tmp/opencode/kotlinc-dist
# ALL 87 PASSED
```

Coverage added this round: request parsing happy paths and every malformed case
(short `clientDataHash`, empty `rpId`, non-map body, missing algorithm list,
null receiver); option defaults (absent `rk`/`uv` are false for makeCredential
but **true** for getAssertion's `uv`/`up`, per spec); authenticator data layout
offsets; sign count big-endianness; and the approval invariants — a denied gate
blocks both commands and **a gate that throws is treated as denial, never as
consent**.

### Gradle now configures successfully

`gradle projects` passes. Three build-script bugs were fixed to get there, all
found by actually running Gradle rather than reading it:

1. `proto.srcDir(...)` inside `sourceSets` is not valid Kotlin DSL. The protobuf
   plugin adds `proto` at runtime, so there is no typed accessor; it needs
   `withGroovyBuilder`.
2. My first fix for that closed the `android` block early, which made the
   nested `plugins` inside `protobuf` look like a second top-level `plugins`
   block. Gradle rejected the whole script.
3. Earlier: the root build applied `kotlin.plugin.compose` at 1.9.24, but that
   plugin only exists from Kotlin 2.0.

`local.properties` is written and `.gitignore`d.

### Build files: three real bugs fixed

1. Root `build.gradle.kts` applied `kotlin.plugin.compose` at 1.9.24, but that
   plugin only exists from Kotlin 2.0. Bumped to 2.0.21.
2. `app/build.gradle.kts` had `proto.srcDir("../proto")`, which resolves to
   `gruntd/proto` — wrong. The shared contract is at the repo root: `../../proto`.
3. No unit-test wiring, and `androidx.biometric` was pinned at 1.1.0, which
   lacks the modern per-use auth helpers.

### To build once the toolchain is present

```sh
sudo apt-get install -y openjdk-17-jdk          # or 21; 25 will NOT work
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
# Android SDK + licences, then:
cd gruntd && ./gradlew :app:testDebugUnitTest
            ./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Still open

1. ~~Kotlin or Rust on the phone?~~ **ANSWERED 2026-12-31: Kotlin.** Decided by
   the user. Keystore/StrongBox is a Kotlin API; JNI to it is not worth it.
2. ~~StrongBox key ceiling / HKDF workaround.~~ **MOOT.** The connected phone
   has no StrongBox, so the ~16-key ceiling does not apply. TEE keystore allows
   far more keys. The HKDF master-key workaround is **not needed** and should
   not be built.
3. ~~Is the TEE fallback acceptable?~~ **FORCED.** There is no StrongBox to
   fall back from. TEE is the only option on this hardware. Confirmed by
   `INTERFACES.md` "DEVICE REALITY CHECK". The user has been told; the code
   should treat StrongBox as a preference, not a requirement.
4. ~~Tailnet listener: can `gruntd` bind a gRPC listener with a pinnable cert?~~
   **ANSWERED 2027-01-01: the networking part is yes.** The phone is on the
   tailnet at `100.101.179.78` and the laptop reaches it directly over IPv6 in
   ~53 ms with no relay. Only the mTLS certificate detail remains, and that is
   a later step. See "the app runs on the phone" above.
5. **R1 wording.** Now that StrongBox is off the table, does R1 say "TEE-backed
   keystore" instead of "StrongBox"? Documentation change only.
6. **The COSE public key.** `CredentialKeys` exposes no key material, so
   `makeCredential` cannot build attested credential data. It needs a
   `publicKey(alias)` method; until then attestation is invalid. See the
   placeholder in `Ctap2Core`.

## Things earlier sessions got wrong (do not repeat)

1. "The FIDO HID layer must be hand-written." Wrong — `soft-fido2-transport`.
2. "`chirpy` is not in the design library." Wrong — it is the tenth style.
3. "Tailscale is missing." Wrong — `/usr/bin/tailscale`.
4. **"Chrome does not enumerate uhid devices for WebAuthn."** Wrong, and it was
   the top-priority risk. See above.
5. "`ATTRS{idVendor}` will match the virtual device." Wrong — use `KERNELS`.
6. **"The phone has StrongBox."** Never checked until a device was connected.
   It does not. Every session until now wrote `setIsStrongBoxBacked(true)` as
   if it were a fact. **Probe the hardware before designing for it.**

## Rejected, do not reintroduce

No ambient / pocket / sensor-based auto-approval, in any form, including
"slightly extended". The defect is the shape of the rule (conditional expiry),
not its size. Same objection kills geofencing, time-of-day rules, and Bluetooth
proximity.

## Suggested next steps, in order

### Harness limit: the agent browser CANNOT run WebAuthn (do not retry)

The agent browser toolset refuses credential ceremonies by design:

```
browser.sign_in_required — 127.0.0.1 asked for a passkey or security key
(WebAuthn). The desktop browser refused it at once with NotAllowedError:
agent tools cannot complete a passkey or security-key sign-in.
```

And it cannot open privileged `chrome://` pages, so `chrome://device-log` is
out of reach too. **These WebAuthn checks must be run by the human, in their own
browser.** Do not burn a session rediscovering this.

What an agent *can* do, and should prefer, is drive `/dev/hidrawN` directly with
raw CTAPHID + CTAP2 bytes (see the probe pattern in this file's history). That
answers every question except "does this specific Chrome build accept it", which
is what the human's `chrome://device-log` paste is for. `probe/webauthn-probe.html`
is a ready-made page for the human to serve and click.

### The steps

Steps 1-4 below are **done**; kept so the next session knows what was already
proven and does not redo it.

1. ~~`sudo setup-udev.sh`, then log out and back in.~~ **Done.** The module
   loads, the rule applies, `/dev/uhid` is `root:uhid 0660`. Note: your shell
   still needs the logout/login for the `uhid` group; the daemon runs under
   `sudo` so it does not care.
2. ~~`sudo apt-get install -y libfido2-dev libfido2-1 fido2-tools`.~~ **Done.**
3. ~~Confirm `/dev/hidrawN`, `HID_ID`, `ID_FIDO_TOKEN`, `fido2-token -L`.~~
   **Done**, see the evidence block above.
4. ~~Browser check.~~ **Done — Chrome reached the device.** See the evidence
   block above. The `getInfo` canonical-CBOR bug it found is fixed and
   re-verified. Optionally re-run for a clean end-to-end confirmation:
   `probe/webauthn-probe.html`, served with
   `python3 -m http.server 8777 --bind 127.0.0.1` from `probe/`. Expect it to
   pass `getInfo` and stop at `makeCredential`.
5. ~~Wire `GrpcPhone`.~~ **Done.** `grunt/src/grpc_phone.rs` implements `Phone`
   over `tonic`; `main.rs` selects it with `GRUNT_PHONE_ENDPOINT`. Verified
   over a real socket — see "Step 3" below.
6. **Next: stand up `gruntd` on the phone.** The laptop side of step 3 is
   complete; the phone side is still Kotlin stubs (`gruntd/`). That is the next
   real work, and it needs a phone or an Android toolchain.
7. Then answer the four open questions and build the Chirpy Compose theme.

## Step 3 (gRPC transport) — what was built and how it was proven

`grunt` now speaks CTAP2 to a phone over gRPC, or to `StubPhone` with no phone.

| File | What |
| --- | --- |
| `grunt/build.rs` | compiles `proto/grunt.proto` with `tonic-prost-build`; vendored `protoc` |
| `grunt/src/grpc_phone.rs` | `GrpcPhone: Phone`, owns a current-thread tokio runtime |
| `grunt/src/grpc_test_server.rs` | in-process `GruntTransport` server (feature `test-support`) |
| `grunt/tests/phone_transport.rs` | 6 integration tests over a real loopback gRPC stream |
| `grunt/examples/mock_phoned.rs` | standalone stand-in for `gruntd`, for manual runs |

### Proof, not assertion

- `cargo test` → 28 unit tests pass (default).
- `cargo test --features test-support` → 34 pass, including 6 integration tests
  that push real CTAP2 bytes through `GrpcPhone` over a loopback gRPC stream.
- The timeout test was **mutation-tested**: disabling the timeout in
  `grpc_phone.rs` makes `a_silent_phone_times_out` fail, so the test is
  load-bearing rather than decorative.
- `examples/mock_phoned.rs` was run for real: `GrpcPhone` → TCP → HTTP/2 → gRPC
  → mock returned CTAP2 status `0x00` for `getInfo` and `0x01` (refused) for
  `makeCredential`. Mock log confirmed both command bytes arrived.
- Release binary contains **zero** test-server symbols (`nm | grep -c` → 0).

### Gotchas worth keeping

1. **tonic 0.14 moved codegen.** `tonic_build::configure()` no longer exists;
   it is `tonic_prost_build::configure()`, and `tonic-prost` must be a direct
   dependency because generated code names `tonic_prost::ProstCodec`.
2. **`connect_lazy()` panics outside a runtime** ("there is no reactor
   running"). `GrpcPhone::new` builds the channel inside `runtime.enter()`.
3. **`soft-fido2`-style event constants do not apply here**, but the same
   lesson does: check generated output, do not trust the sketch. The real
   paths are `pb::FrameType` and `pb::grunt_transport_server::*`, not the
   `pb::frame::Type` in the first draft of `INTERFACES.md`.
4. **`cancel()` only covers pre-cancellation.** A cancel arriving while
   `transact` is blocked cannot interrupt the in-flight stream; the timeout
   bounds the damage. Documented in `grpc_phone.rs`; do not assume otherwise.
5. **Integration tests need the `test-support` feature.** `[[test]]` has
   `required-features`, so plain `cargo test` skips rather than fails.

### Running it against the mock phone

```sh
cd grunt
cargo run --features test-support --example mock_phoned -- 127.0.0.1:50051
# in another shell:
GRUNT_PHONE_ENDPOINT=http://127.0.0.1:50051 sudo -E ./target/debug/grunt
```

The mock answers `getInfo` and refuses everything else. A real `gruntd` is what
replaces it.

## The app UI (2027-01-01)

The app now has a real interface rather than a status line. Chirpy throughout,
with the shell, palette and type scale from the design library's
`chirpy/tokens.css`.

| Screen | What it does |
| --- | --- |
| Devices | Add a PC by address, check reachability, remove |
| Credentials | Every passkey stored, with its key alias and sign count |
| Activity | Approval decisions, newest first, in memory only |
| Settings | Theme, connection, approval window, the auto-approve warning |

### The connection check is a TCP connect, not a ping

`ConnectionChecker` completes a TCP handshake against the port `grunt`
listens on. An ICMP ping would prove the host is up but not that the daemon is
running, and "the address is right but nothing is listening" is the failure a
user actually hits. The reason is reported in words: `connection refused (is
grunt running?)` rather than `unreachable`.

### Auto-approve is on, and says so

`AutoApproveGate` grants every signature without a prompt, because nobody is
holding the phone. It **removes R2**. The settings screen carries a warning,
and every other screen shows a persistent banner, so it cannot be forgotten.

Two things follow, and they must stay in step:

- `AuthenticatorService` picks the gate and the key policy together. An
  auto-approving gate with auth-required keys would fail every signature with
  `KEY_USER_NOT_AUTHENTICATED`; the keys are created with
  `setUserAuthenticationRequired(false)` to match.
- Turning auto-approve off restores `DenyAllApprovalGate`, not a prompt: the
  service has no `FragmentActivity`, and `BiometricPrompt` needs one. The
  hardware still enforces the fingerprint because the keys demand it.
  `BiometricApprovalGate` is the implementation for when the prompt is driven
  from an activity again.

### The server runs in a foreground service

`AuthenticatorService` owns the gRPC server and the CTAP2 core, with a
persistent notification. Android suspends backgrounded apps, which would make
the phone unreachable exactly when it is in a pocket, which is when a passkey
is needed. `START_STICKY` so it comes back if killed for memory.

### The approval cache, and why it is the boring version

`ApprovalCache` amortises the gesture: one approval per site, wall-clock
window, default 15 minutes. The tests pin the property that makes it safe:
**re-recording does not extend the window**. If it did, a client issuing
requests continuously would hold the window open forever, which is exactly the
attacker-controlled expiry `PLAN.md` rejects. Scope is per relying party, and
a denial is never cached.

### Tests

132 JVM tests, `./gradlew :app:testDebugUnitTest`. New this round: 12 for the
approval cache, including the no-extension property and that a denial is not
cached.
