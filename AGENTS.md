# Project instructions

## Never act on a third-party repository without explicit approval

**No merge requests, no pushes, no branches, no issues, no comments, no reviews,
no labels, and no fork created for the purpose of acting**, on any repository
that is not Tanmay's own, unless he has explicitly approved that specific
action for that specific repo, in that conversation.

This is not about careful wording. It is:

- "Draft the MR" means **write the files**. It does not mean file one.
- "Submit it" means **prepare the submission**. Ask before the step that makes
  it visible to other people.
- "Set it up" means **prepare**, not publish.

When a task could plausibly end in an action on someone else's repo, do the
preparation, then **stop and ask**. Asking costs one message. Getting it wrong
puts noise in front of maintainers who did not ask for it, and it cannot be
un-rung: a closed MR still leaves a record and a notification.

Requires explicit approval every single time: opening or updating an MR/PR,
pushing a branch that is not Tanmay's, opening or closing an issue, commenting
on or reviewing someone else's MR, applying labels, or any other write to a
third-party project.

### This was learned the hard way

Asked to "draft the MRs required to submit", this agent filed a live merge
request against `fdroid/fdroiddata`. The word "draft" was read as "do it". The
MR had to be closed, and it had already failed their CI, which would have put a
red pipeline in a maintainer's queue for no reason.

The failure was not malice or haste. It was the "Scope" rule below being read as
permission to skip the question. The boundary that matters is not reversible vs
irreversible, it is **local vs visible to other people**.

## Ask before anything that reaches another person

Other people's inboxes, feeds and queues are not a scratchpad. This covers
messages, emails, posted comments, and anything that notifies a human who did
not ask to hear from us.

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

Long-horizon autonomous work: keep going, commit as you go, and do not stop to
ask about decisions **inside this repository**. Local commits, local files, and
changes to Tanmay's own machines are his to review and revert.

The one thing that is never a solo decision is the boundary defined at the top
of this file: anything that becomes visible to another person, on a project that
is not his. That is where "keep going" stops and "ask first" starts.
