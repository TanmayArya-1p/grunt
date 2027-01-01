# `sudo` via PAM: considered and rejected

Status: **not supported, and not recommended.** The code existed and was
removed. This file records why, so the reasoning is not re-derived.

If you want it anyway, the mechanism is at the bottom. Nothing here is
load-bearing for the rest of the project.

## What was built

An earlier version of `install.sh` offered `--sudo`, which configured
`pam_u2f` so `sudo` would accept a phone approval:

```
auth sufficient pam_u2f.so authfile=/etc/grunt/u2f_mappings cue
```

It worked, in the sense that it was written, tested, and shellcheck-clean. It
was removed because the idea is wrong, not the implementation.

## Why it was removed

### The threat model is inverted

`sudo` protects a machine you are already sitting at, already logged into,
already holding. grunt exists for the case where the *laptop* might be
compromised. But if the laptop is compromised, so is the `sudo` prompt: anyone
with code execution gets root a dozen other ways. This adds ceremony to the one
path where it buys least.

### It makes your own machine less available

Every other use of grunt fails safe. A website does not log you in and you fall
back to a password. SSH fails and you use another key.

`sudo` failing blocks you from administering your own box, and the failure modes
are exactly the ones you cannot control: a flat battery, a phone left in another
room, a Tailscale hiccup, the approval window expiring at the wrong moment. Root
access should not depend on a second device with a battery.

### The experience is worse than what it replaces

`pam_u2f` installed as `sufficient` runs *first*. You cannot choose to type your
password instead: the phone attempt has to succeed, fail, or time out before PAM
moves on. A reachable phone that you do not notice costs the full approval
window before you get a password prompt.

The fast-failure work in the daemon (unreachable reported in about a second,
rather than the 30-second transaction budget) exists specifically to make this
tolerable. It is still a worse `sudo` than `sudo`.

### It is high-frequency and scripted

SSH logins are occasional and interactive. `sudo` is in shell scripts, Ansible
playbooks, `docker` commands and `apt` invocations. A network round-trip and a
physical gesture in the middle of that path is friction precisely where it hurts
most, and muscle memory means it will be hit many times a day.

### The phone's real advantage does not apply here

The reason to keep keys on a phone rather than a laptop is that the phone has a
**screen the laptop cannot draw over**. That is worth a great deal when
approving a login to a site you do not recognise.

For `sudo` it is worth almost nothing: you already know exactly what you just
typed. A YubiKey works for `sudo` because it is always in the laptop, needs no
battery and no network. grunt has none of those properties.

### And the cooldown weakens it further

After one approval, further requests for the same relying party inside the
configured window skip the gesture. For `sudo` the relying party is the constant
`pam://grunt`, so a single approval covers every `sudo` for the window's
duration. The prompt you are adding is absent for most of the time you would
have it.

## What grunt is for instead

- **WebAuthn**, where phishing resistance and the screen genuinely matter, and
  where failure degrades gracefully to a password.
- **SSH keys**, which are occasional, interactive, and where a hardware-bound
  key is a real upgrade over a file on disk.

Both are unaffected by this decision. SSH in particular is a pure CTAP2 path
through libfido2 and never involved PAM.

## The findings worth keeping

These came out of building it and are true regardless of the decision.

**`sufficient`, never `required`.** Under `required`, anyone who blackholes the
traffic denies you `sudo` on your own machine. A phone is a network device, not
a key in a drawer.

**Never `nouserok`.** It makes authentication *succeed* when the user is absent
from the authfile, including when the authfile is missing or malformed. That is a
bypass, not a fallback, and carries
[CVE-2020-24612](https://access.redhat.com/security/cve/cve-2020-24612).

**The password must stay in the stack.** `pam_u2f` as `sufficient` falls through
to `pam_unix` below it. That is the property that makes the whole thing
recoverable, and it is why `--sudo` never used `required`.

**A root shell already open is the escape hatch.** It never authenticates again,
so a PAM mistake cannot lock you out of it. Any change to `/etc/pam.d/sudo`
should be made with one open.

**`pam_u2f` sends `pam://$HOSTNAME` by default**, which makes credentials
per-host: rename the machine and the registration silently stops matching. That
is why the script pinned `pam://grunt` instead.

## If you still want it

The mechanism, unchanged, for anyone who has read the above and disagrees.

```sh
sudo apt install libpam-u2f

sudo install -d -m 0755 /etc/grunt
pamu2fcfg -i pam://grunt | sudo tee /etc/grunt/u2f_mappings >/dev/null
sudo chmod 0600 /etc/grunt/u2f_mappings

# Back up first, and keep a root shell open in another terminal.
sudo cp -a /etc/pam.d/sudo /etc/pam.d/sudo.bak
sudo sed -i '1i auth sufficient pam_u2f.so authfile=/etc/grunt/u2f_mappings cue' /etc/pam.d/sudo
```

Verify in a **new terminal**, and undo with:

```sh
sudo cp -a /etc/pam.d/sudo.bak /etc/pam.d/sudo
# or simply:
sudo sed -i '/pam_u2f/d' /etc/pam.d/sudo
```

`install.sh --uninstall` no longer manages this, but it will tell you if a
`pam_u2f` line is still present on the machine.
