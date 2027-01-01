# Testing WebAuthn end to end

How to prove the whole path works: a browser on the laptop, `grunt` presenting a
virtual key, `gruntd` signing on the phone.

## The shape of it

```
Chrome / ssh / pam_u2f            (the relying-party client)
        |
     libfido2                     (enumerates udev, speaks CTAPHID)
        |
     /dev/hidrawN                 (the virtual device, created by grunt)
        |
      grunt  ------------------> gruntd
     (laptop)     tailnet        (phone)
                                 keys in the Keystore
```

The laptop is a wire. The phone holds the keys and decides. Test in a browser on
the **laptop**; the phone is the authenticator.

## 1. Start the phone

Install the APK and open it. The header shows **Listening** and the Devices
screen shows the address the laptop needs:

```
100.101.179.78:50051
```

If it says **Stopped**, the foreground service did not start. Check
`adb logcat -s gruntd:*`.

## 2. Start the laptop side

The daemon needs `/dev/uhid`, which is root-only by default:

```sh
sudo /home/tanmay/phone-passkey/setup-udev.sh   # once, then log out and back in
```

Then point it at the phone and run it:

```sh
cd /home/tanmay/phone-passkey/grunt
GRUNT_PHONE_ENDPOINT=http://100.101.179.78:50051 sudo -E ./target/debug/grunt
```

Expect:

```
grunt: phone transport: gRPC -> http://100.101.179.78:50051
grunt: registering virtual FIDO HID device "grunt" (vid=0x1209 pid=0xf1d0)
grunt: device started, waiting for CTAPHID traffic
```

With no `GRUNT_PHONE_ENDPOINT` it uses `StubPhone`, which answers `getInfo` and
nothing else. Useful for checking the HID layer alone.

## 3. Confirm libfido2 sees it

```sh
fido2-token -L
# /dev/hidraw1: vendor=0x1209, product=0xf1d0 ( grunt)
```

`fido2-token -I /dev/hidrawN` prints `caps: 0x00 (nowink, nocbor, msg)`. That is
**not** an error: the `caps:` line is libfido2's client-side flag word, not the
CTAPHID capability byte. The device advertises CBOR correctly on the wire. See
`docs/TROUBLESHOOTING.md` for why this was chased and settled.

## 4. A browser

Chrome and Firefox both enumerate the device; it appears as a normal
`/dev/hidrawN` because Chrome reads the `hidraw` subsystem through libudev and
does not filter on transport.

Watch what Chrome is doing:

- `chrome://device-log` — shows the device being detected and CTAP2 traffic.
  Add `?types=FIDO` to filter out Bluetooth noise.

Then a real ceremony. `tools/webauthn-probe.html` in this repo is set up for it:

```sh
cd /home/tanmay/phone-passkey/probe
python3 -m http.server 8777 --bind 127.0.0.1
# then open http://127.0.0.1:8777/webauthn-probe.html
```

It must be served over `localhost` or `https`; WebAuthn refuses a `file://`
page. The page runs `navigator.credentials.create()` and prints each stage.

Expect: a notification on the phone naming the site, then the gesture, then a
credential. `webauthn.io` is also useful as a third-party RP.

### What approval looks like

Whatever the mode is set to in Settings, this is the gate:

| Mode | What happens |
| --- | --- |
| Fingerprint | A biometric prompt on the phone |
| Shake | A notification names the site; shake the phone twice |
| None | Signs immediately, no notification to act on |

Every signature also produces a **result** notification, because the request
notification disappearing is otherwise indistinguishable from a timeout.

## 5. Without a browser

The three examples exercise the same path with no browser involved, and assert
rather than print:

```sh
cd /home/tanmay/phone-passkey/grunt

cargo run --example e2e_getinfo -- http://100.101.179.78:50051

cargo run --example e2e_register -- http://100.101.179.78:50051 webauthn.test
# prints the credential id and COSE key for the next step

cargo run --example e2e_assert -- http://100.101.179.78:50051 webauthn.test \
    <credential-id-hex> <cose-key-hex>
```

`e2e_assert` verifies the ECDSA signature against the credential public key with
`ring`, and checks `rpIdHash` is `SHA-256(rpId)`. If it prints
`SIGNATURE VERIFIES`, the whole path works: real hardware key, real gesture,
valid assertion.

## Troubleshooting

**`connection refused (is grunt running?)`** — the phone is not listening, or
you are pointing at the wrong address. The Devices screen shows the right one.

**The phone never signs.** Check the mode. On Fingerprint with no fingerprint
enrolled there is nothing to prompt with; Settings offers a way to enrol.

**`KEY_USER_NOT_AUTHENTICATED`** — a credential key was created while the mode
was Fingerprint, so it demands a biometric token, and the current mode cannot
produce one. The modes and the key policy must match; see `ApprovalMode`. Wipe
the app's data to get fresh keys.

**Nothing in `chrome://device-log`** — check `/dev/hidraw1` exists and has
`ID_FIDO_TOKEN=1`:

```sh
udevadm info /dev/hidraw1 | grep ID_FIDO
```

If the device is missing, check `/sys/class/misc/uhid` exists. A `/dev/uhid`
node on its own proves nothing: the module can be unloaded and the node left
over from an earlier boot.

**The tablet/phone screen is off and nothing happens.** Android suspends
backgrounded apps. The foreground service is what keeps `gruntd` reachable, so
if it was killed the app has to be reopened.
