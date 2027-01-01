# Licence

This repository contains two separate programs under two different licences.
That is not an oversight, and it is not negotiable: it follows from one
dependency.

## The phone app (`gruntd/`) — MIT

The Android app is MIT. See [`LICENSE`](LICENSE).

It has no copyleft dependency. Its whole tree is AndroidX, Jetpack Compose,
Material 3 and gRPC, all Apache-2.0. This is the part that gets distributed (an
APK is a distribution), and it is the part F-Droid would ship.

## The laptop daemon (`grunt/`) — AGPL-3.0

The daemon is AGPL-3.0. See [`grunt/LICENSE`](grunt/LICENSE).

It links `soft-fido2-transport`, which is AGPL-3.0. That crate provides the
virtual UHID device and the CTAPHID framing, which is most of what the daemon
does, so the daemon is a derivative work and must carry the same licence.

There is no way to make this MIT without either replacing that crate or
reimplementing UHID and CTAPHID, and neither is worth doing for a personal tool.

### Why this is fine in practice

The daemon is built from source on the machine that uses it. Nothing is
redistributed, so the AGPL's network clause is not triggered: you are not
offering a modified version to anyone over a network, you are running it for
yourself.

If you *did* want to redistribute a built binary, the AGPL would require you to
offer the corresponding source. That is the whole obligation, and it is
satisfied by pointing at this repository.

## The split, in one line

| Component | Licence | Why |
| --- | --- | --- |
| `gruntd/` (Android app) | MIT | No copyleft dependencies |
| `grunt/` (laptop daemon) | AGPL-3.0 | Links `soft-fido2-transport` |
| `proto/`, `docs/`, `udev/`, scripts | MIT | Shared, no copyleft dependency |

## Permissive deps

For reference, every dependency of both programs is permissive apart from that
one crate:

- **MIT or Apache-2.0** — tokio, tonic, hyper, serde, prost, most of crates.io
- **Apache-2.0** — the Android SDK stack, gRPC
- **ISC / Zlib / Unlicense / BSD-3-Clause** — `ring`, `untrusted`, `foldhash`,
  `matchit`, `aho-corasick`, `memchr`
- **AGPL-3.0** — `soft-fido2-transport`, daemon only
