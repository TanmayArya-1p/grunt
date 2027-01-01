# F-Droid submission: prepared, then dropped

**Not filed, and not going to be.** Kept because the work is sound and the
reason for stopping may not always apply.

## Why it was dropped

F-Droid's [inclusion policy](https://f-droid.org/docs/Inclusion_Policy/) asks
that an application "should have been actively developed for at least 6 months
in public" unless it has users, the author maintains other F-Droid apps, or it
was built for an event. This project is newer than that, and none of the
exceptions apply.

That is a reasonable rule and not worth arguing with. Publishing is not blocked
by it either: the app is installable from GitHub releases, and `fastlane/` is
standard listing metadata that any store reads.

## What is here

| File | What it is |
| --- | --- |
| `me.onetincan.grunt.yml` | the build metadata, in `rewritemeta` canonical form |
| `RFP-DRAFT.md` | a Request For Packaging issue, written against their template |
| `MR-DESCRIPTION.md` | the merge request description, if it ever goes that way |
| `SUBMITTING.md` | the steps, and the local setup that is not obvious |
| `check.sh` | runs their three gates locally |

## It passes their tooling

Verified against a release APK built from the tagged commit:

```
fdroid lint me.onetincan.grunt          # no findings
fdroid rewritemeta me.onetincan.grunt   # no diff
fdroid scanner --exit-code <apk>        # exit 0
```

The scanner result is the meaningful one. It checks the APK against F-Droid's
non-free signature database, so exit 0 means no gRPC, OkHttp or protobuf class
is flagged as proprietary. That was the largest unknown in the submission and it
is closed.

## Resuming this

`check.sh` needs `fdroiddata` cloned and `fdroidserver` installed; the setup is
in `SUBMITTING.md`, including the two failures that look like bugs and are not.

The metadata pins `commit: v0.1.0`. If the tag has moved since, re-tag or update
the pin, or F-Droid builds a commit that is not the release.

Also worth reading before filing: `fdroiddata`'s own `CONTRIBUTING.md`, which
asks first-time contributors to open an RFP issue rather than a merge request,
and which notes that CI runs on the fork. Both were missed on the first attempt
here.

## What outlived the decision

Two things came out of this and should stay regardless:

- **`fastlane/metadata/android/en-US/`** is the standard Android store listing
  format, and it works for Play, Obtainable and F-Droid alike. The app has real
  store copy, screenshots and a feature graphic now.
- **The application ID is `me.onetincan.grunt`**, changed so it stems from a
  domain the project owns. That is a general good rather than a submission
  requirement, and it was better done before any release than after.
