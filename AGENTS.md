# Project instructions

## Verifying changes

Run the cheap check first. `gruntd/verify-kotlin.sh` compiles and runs the
Android-free Kotlin tests (CBOR, CTAP2, credential storage) with a standalone
`kotlinc` and no Gradle, no SDK, no daemon. Seconds, not minutes.

Only reach for Gradle (`gruntd/build.sh`) when the change touches Android APIs,
resources, the manifest, or when you are about to push. The Gradle path carries
about nine seconds of JVM and configuration overhead before it does any work.

Rust is `cargo test --manifest-path grunt/Cargo.toml --features test-support`.

## Supplied inputs

If a task depends on supplied artwork or another binary input, confirm the file
is present and final **before** generating a replacement for it. Tracing a
supplied logo by hand is not a shortcut, it is a second drawing of someone
else's asset.

## Third-party sources

Facts about external tools, formats and requirements come from the tool's own
documentation, fetched, not from memory. Cite the URL. If it cannot be verified,
say so and flag the gap rather than filling it with a plausible answer.

## Scope

Long-horizon autonomous work: keep going, commit as you go, do not stop to ask
for approval on decisions that are reversible. Ask when a decision is hard to
undo or when two instructions conflict.
