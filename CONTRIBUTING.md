# Contributing

Bug reports and patches are welcome. This is a security tool, so the bar for
correctness is higher than usual and the bar for features is higher still.

## Before you start

For anything larger than a fix, open an issue first. [`ROADMAP.md`](ROADMAP.md)
lists the open work, so it is worth checking whether something is already
planned before starting. The project has a strong
bias against feature growth: every capability is something that has to be
reasoned about at a `sudo` prompt, and unused surface area is a liability in an
authenticator.

## Building and testing

```sh
# The laptop daemon
cargo test --manifest-path grunt/Cargo.toml --features test-support
cargo fmt --manifest-path grunt/Cargo.toml
cargo clippy --manifest-path grunt/Cargo.toml --all-targets --features test-support

# The phone app
gruntd/build.sh                # tests + debug APK
```

`gruntd/build.sh` sets the environment the Android build needs (JDK 21, the SDK
path, IPv4 preference) so the incantation is not retyped. If you have a
`kotlinc` distribution you can skip Gradle for the Android-free logic:

```sh
gruntd/verify-kotlin.sh
```

That runs the CBOR, CTAP2 and credential-store tests in seconds. Reach for
Gradle when you touch Android APIs, resources or the manifest.

## What CI runs

Three jobs, all required: Rust (fmt, clippy with `-D warnings`, tests), Android
(unit tests, debug build) and scripts (shellcheck on every shell script, byte
compilation). Run them locally before pushing; `git push` and waiting is slower
than running them yourself.

## Style

Match the surrounding code. Two conventions are not negotiable:

**Comments explain why, not what.** The codebase is dense with comments, and
every one of them is about a decision, a constraint, or a failure that was hit.
`// increment the counter` is noise. `// 0 is reserved, so a peer that omits the
field is an error rather than a default` is the kind of thing that belongs.

**Failures say what to do.** An error that reports a symptom sends the reader to
the source. An error that names the cause and the fix does not. Compare
`permission denied` with `run this to fix it: sudo ./setup-udev.sh`.

## Security

If your change touches key handling, approval gating, or the transport, say so
in the pull request and explain what you checked. The relevant invariants are
documented in `docs/design/DECISIONS.md`.

Do not open a public issue for a vulnerability. See [SECURITY.md](SECURITY.md).
