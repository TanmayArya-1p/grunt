# Troubleshooting

Failure modes that cost real time to diagnose, with what they actually mean.
Everything here was hit on real hardware, not reasoned about.

The two things to reach for first:

```sh
./probe-discovery.sh      # can libfido2 see the device at all?
./setup-udev.sh --check   # is /dev/uhid access correctly in place?
```

Neither needs root or changes anything.

## The device is not there at all

**Symptom:** `fido2-token -L` prints nothing. Browsers do not offer a security
key. `ssh` behaves as though no key were plugged in. No error anywhere.

**Cause:** almost always that libfido2 cannot see the HID node, and libfido2
reports this by silence rather than by an error.

**Check:**

```sh
pgrep -af 'target/release/grunt'   # is the daemon running?
ls -l /dev/hidraw*                 # does a node exist?
./probe-discovery.sh               # does it declare the FIDO usage page?
```

libfido2 finds a FIDO device by opening each `/dev/hidrawN`, reading the HID
report descriptor, and requiring `usage_page == 0xF1D0`. It does not match on
VID/PID. If the descriptor lacks that usage page, the node is skipped with no
message, which is why this looks like "nothing happened" rather than "wrong
device".

## `/dev/uhid` is missing or not writable

```sh
./setup-udev.sh --check
sudo ./setup-udev.sh
```

Two distinct causes, and the check tells them apart:

- **The node is absent.** The `uhid` kernel module is not loaded. On most
  kernels it is loadable rather than built in, and a stale node can survive a
  reboot with no driver behind it. `setup-udev.sh` persists the module load in
  `/etc/modules-load.d/uhid.conf` so this does not recur on a cold boot.
- **The node exists but has the wrong group or mode.** The udev rule did not
  apply, or the user is not in the `uhid` group yet. Group membership only takes
  effect in a new session, so log out and back in.

The authfile path matters here: `KERNELS=="0003:1209:F1D0.*"` in
`udev/90-grunt.rules`. If the daemon registers with different IDs the rule
stops matching silently. The IDs are an interface, not a preference.

## `fido2-token -I` says `caps: 0x00 (nowink, nocbor, msg)`

**This is not a bug, and it is not our device.** It is libfido2's behaviour on
any plain HID token, including a real YubiKey.

- The `caps:` line is `fido_dev_flags(dev)`, which returns `dev->attr.flags`
  (`src/dev.c`). That is a client-side hint, not the CTAPHID INIT capability
  byte.
- The INIT caps byte is a different field. Our device returns `0x04` (CBOR),
  which is what `fido_dev_is_fido2()` reads, and that is the one that decides
  whether CTAP2 or CTAP1 is used.
- `attr.flags` is only populated after libfido2 has probed for CTAP2, which
  `fido2-token -I` does before that point, so it reads zero.
- `msg` rather than `nomsg` on that line confirms the CTAPHID message path is in
  use.

Do not "fix" this. It cost an hour to prove.

## Chrome rejects `getInfo` with a CBOR parse error

```
CBOR parse error from GetInfo response 'Map keys must be strictly monotonically
increasing based on byte length and then by byte-wise lexical order.'
```

CTAP2 mandates **canonical CBOR**: map keys sorted by encoded length first, then
byte-wise lexically. A map with `versions`, `aaguid`, `options` in that order is
rejected; the correct order is `aaguid`(6), `options`(7), `versions`(8).

The failure cascade this produces is misleading. The same root cause shows up in
the log as `The device only supports the U2F protocol` and `Ignoring status 1`,
which look like separate protocol problems and are not. Pinned by
`get_info_keys_are_canonical`.

## `KEY_USER_NOT_AUTHENTICATED` after a good fingerprint

A Keystore key created with `setUserAuthenticationRequired(true)` refuses to
sign unless the operation is bound to the authorisation. That means passing a
`CryptoObject` to `BiometricPrompt` and signing inside its success callback. A
bare "the user said yes" is not enough, however convincing the prompt looked.

This is also why approval modes cannot be mixed with key policy: only
fingerprint mode can use hardware-bound keys, because only a `BiometricPrompt`
can produce the authorisation token the Keystore wants. Shake and auto modes
must create keys with `requireUserAuth = false`. Mixing them produces this error
on every attempt.

Reinstall the app after changing modes. Credentials created under one mode
cannot sign under another, and the mismatch looks like a broken key.

## A test run that passes while running zero tests

Seen once during the Gradle setup: the task reported success and executed
nothing, because the test source set was not being picked up.

Zero tests is a pass. Anything that reports a green build should also report a
count, and if it cannot, the count should be checked by hand at least once after
changing the build configuration.

## Gradle dependency resolution hangs

IPv6 resolves but is not routable on some machines, so JVM dependency
resolution blocks rather than failing:

```sh
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
```

`gruntd/build.sh` sets this.

## AGP rejects the JDK

AGP 8.5 does not accept JDK 25, which is the default on some distributions. Use
JDK 21. `gruntd/build.sh` points `JAVA_HOME` at it and fails with a clear
message if it is missing.

## `adb install` is blocked by Play Protect

Use `adb install -r -d`. The `-d` allows a downgrade, which is what Play Protect
is objecting to on a reinstall.

Note that `pm clear` is blocked on some OEM builds (OPPO, OnePlus). Reset app
state by uninstalling and reinstalling.
