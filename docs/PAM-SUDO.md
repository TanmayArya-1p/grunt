# Using grunt for `sudo`

Status: **the code is written and tested; the PAM configuration is not yet
applied on this machine.** Nothing here is load-bearing until you run it.

## The short version

```sh
sudo apt install libpam-u2f
sudo ./setup-pam-u2f.sh
```

Then `sudo` accepts either a phone approval or your password. The password
never goes away, on purpose.

## Why no CTAP1 code was needed

`pam_u2f` is a thin wrapper over libfido2, and libfido2 chooses the protocol
from one bit in the CTAPHID INIT response. If `FIDO_CAP_CBOR` (0x04) is set, it
speaks CTAP2; if not, it falls back to CTAP1/U2F. grunt advertises CBOR, so
`pam_u2f` uses CTAP2, which is already implemented.

That bit is now pinned by `grunt/tests/ctaphid_contract.rs`, which drives the
real CTAPHID handler rather than reading a constant. Flipping it in the
dependency makes the test fail with an explanation. Before that test, a crate
upgrade could have dropped it and broken `sudo` with an error that blamed the
key.

## The three defence layers, in order of how much they matter

### 1. The password stays

`/etc/pam.d/sudo` gets:

```
auth sufficient pam_u2f.so authfile=/etc/grunt/u2f_mappings cue
```

`sufficient` means a successful touch skips the rest of the auth stack, and any
failure falls through to `pam_unix` below. A phone that is flat, asleep, or off
the tailnet costs you one touch attempt and then you type your password.

`required` would be wrong here. A phone is a network device with a battery, not
a key in a drawer, and under `required` an attacker who blackholes the traffic
denies you `sudo` on your own machine. Availability is part of the threat model.

### 2. `nouserok` is never written

`nouserok` makes authentication **succeed** when the user is absent from the
authfile, or when the authfile is missing or malformed. That is not a
fallback, it is a bypass, and it carries
[CVE-2020-24612](https://access.redhat.com/security/cve/CVE-2020-24612). The
setup script does not write it and the comment in `/etc/pam.d/sudo` says why, so
a later edit does not reintroduce it.

### 3. Fast failure

The relay gives up on an unreachable phone in about a second, not the full 30 s
transaction budget. This is what makes `sufficient` actually useful: PAM can
only fall through to the password once grunt has stopped waiting.

`PhoneError` distinguishes the two cases:

| Error | Meaning | Behaviour |
| --- | --- | --- |
| `Unreachable` | No connection at all: tailnet down, phone off, nothing listening | Fail in ~1 s, fall through to password |
| `Timeout` | Connected, but no answer within the budget | The phone is probably showing a prompt; wait |

`GrpcPhone::reachable()` is the probe, and it is bounded by the connect budget
rather than the transaction budget.

## The appId decision

`pam_u2f` defaults the application id to `pam://$HOSTNAME`, which makes every
credential per-host: rename the laptop and the existing registration silently
stops matching. It fails at the worst moment, at a `sudo` prompt, and looks like
a broken key.

`setup-pam-u2f.sh` pins it to `pam://grunt` instead. The tradeoff, stated
honestly:

| | Pinned (`pam://grunt`) | Default (`pam://$HOSTNAME`) |
| --- | --- | --- |
| Survives a hostname change | Yes | No, silently |
| Scope of a stolen credential | Any machine using the pin | Only the machine it was made for |
| One registration covers | sudo, su, login | Per hostname |

Pinning is the default because a silently invalidated credential is the worse
failure, and the phone is the real second factor either way. Set
`GRUNT_PAM_APPID=hostname` to keep the per-host behaviour.

## What a PAM request looks like on the phone

`pam://grunt` is not an origin. No certificate or registry vouches for it; it is
a local convention. The approval screen says so rather than dressing it up:

- A website shows `SIGNING IN TO example.com`, with no gloss, because a domain
  is something the user can check themselves.
- A local login shows `LOGIN ON grunt`, with a sentence explaining that the name
  is whatever the machine calls itself and is only as trustworthy as the machine.
- An identifier grunt does not recognise shows `REQUEST FROM <id>` and
  explicitly makes no claim about it.

This is the same reasoning as the all-zero AAGUID: do not assert an identity you
cannot back.

## Lockout recovery

A PAM mistake locks out `sudo`, `su` and login at once. Before the script writes
anything it:

1. Refuses to run unless a root session is already logged in, or you explicitly
   accept the risk.
2. Copies `/etc/pam.d/sudo` to a timestamped backup and prints the rollback
   command.
3. Refuses to edit a file that does not contain `@include common-auth`, since
   that means it is not the file it expects.

If `sudo` breaks anyway, from an already-open root shell:

```sh
sudo cp /etc/pam.d/sudo.grunt-backup-<timestamp> /etc/pam.d/sudo
```

or, to remove just the grunt line:

```sh
sudo sed -i '/pam_u2f/d' /etc/pam.d/sudo
```

## Testing it

Check the escape hatch **before** relying on it. Open a second terminal, run
`sudo -i` in it, and leave it open. Then:

```sh
# Password still works (this is the fallback):
sudo -k; sudo true

# Now with the phone nearby, and gruntd running:
sudo -k; sudo true     # expect a phone prompt
```

To test the unreachable path, turn the phone's tailnet off and run `sudo true`.
It should reach the password prompt within about a second, not thirty.

## Honest gaps

- **Not applied on this machine.** The script and the code are tested; the PAM
  configuration has not been installed or exercised. `pamu2fcfg` needs
  `libpam-u2f`, which is not installed here.
- **`su` and login are untouched.** Only `sudo` is configured. The same line
  works in `/etc/pam.d/su`, but a mistake there locks you out of the machine
  entirely, so it is deliberately separate and not automated.
- **No CTAP1.** A client that sends a U2F APDU gets `0x6D00`
  (SW_INS_NOT_SUPPORTED) rather than a wrong parse. Nothing in the current client
  set does this, because libfido2 dispatches on our CBOR capability bit.
- **The pinned appId is a security/availability tradeoff, not a free win.** See
  the table above.
