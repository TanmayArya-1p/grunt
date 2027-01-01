# Security policy

## Reporting a vulnerability

Open a [private security advisory](https://github.com/TanmayArya-1p/grunt/security/advisories/new)
rather than a public issue. If you cannot, email the address on the GitHub
profile.

Please include what you did, what happened, and what you expected. A proof of
concept is welcome; a description of the flaw is enough to start.

There is no bug bounty. This is a personal project and the honest answer is that
you should expect a reply rather than a payment.

## What counts

Anything that lets a signature happen without the user's approval, or that
extracts key material from the phone. Concretely:

- A path to a signature that does not go through the approval gate.
- A way to make the approval screen show something other than what is being
  signed, or to draw over it.
- A way to read credential private keys off the device.
- An authentication bypass in the `sudo` integration.
- A remote attacker reaching the phone's gRPC listener from outside the tailnet.

## What the design does and does not protect against

These are deliberate choices rather than gaps, and they are worth understanding
before reporting one as a bug.

**The keys are in hardware, and this is enforced by the platform.** In
fingerprint mode, credentials are created with
`setUserAuthenticationRequired(true)`, so the Keystore refuses to sign without a
fresh biometric authorisation. A compromised app cannot talk it round. The other
approval modes are weaker, and `docs/design/DECISIONS.md` says exactly how.

**The approval screen is drawn by the phone.** The laptop sends a request; it
cannot influence what the screen says. This is the reason to keep keys on a
phone rather than a laptop, and the reason the screen shows the relying party in
full.

**The transport is plaintext.** gRPC over the tailnet, with no TLS. The
expectation is that it runs inside a VPN such as WireGuard or Tailscale, so the
traffic is encrypted by that layer. Anyone who can reach the phone's listener
can send requests, and the approval gate is the only thing stopping a signature.
mTLS is not implemented.

**The phone is the server.** It listens; the laptop dials. A phone that is off
the network cannot be reached, and the daemon reports that in about a second so
`sudo` can fall through to a password.

**Shake approval is not hardware-bound.** Anyone holding the unlocked phone can
shake it. That is a real reduction from fingerprint mode, which is why the app
states the active mode on every screen and marks the weaker ones in amber.

**The approval cache issues standing grants.** After one approval, further
signatures for the same relying party inside the configured window are not asked
for again. It is per-site and does not slide, and Settings says so.

## Supported versions

Only the current `main`. Fixes are not backported, because there is nothing to
backport to.
