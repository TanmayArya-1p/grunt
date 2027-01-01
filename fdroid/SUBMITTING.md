# Submitting to F-Droid

Everything needed to file the merge request, and the result of running F-Droid's
own tooling locally.

## State

| Check | Result |
| --- | --- |
| `fdroid lint me.onetincan.grunt` | passes, no findings |
| `fdroid rewritemeta me.onetincan.grunt` | no diff, so their CI reformat check passes |
| `fdroid scanner --exit-code <release.apk>` | exit 0, no non-free classes matched |
| Licence | MIT for the app; the AGPL daemon is not part of this submission |
| Anti-features | none apply. Reasoning in the metadata's `MaintainerNotes` |

## What you need to do

Filing needs a GitLab account and a token. Nothing here can do it for you.

```sh
glab auth login --hostname gitlab.com
```

### 1. Fork and branch

```sh
git clone git@gitlab.com:<you>/fdroiddata.git
cd fdroiddata
git checkout -b me.onetincan.grunt
```

Fork via the web UI first if the clone fails. Do not open the MR from a
protected branch; their contributing guide asks for a topic branch.

### 2. Add the metadata

```sh
cp /path/to/grunt/fdroid/me.onetincan.grunt.yml metadata/
git add metadata/me.onetincan.grunt.yml
```

It is already in `rewritemeta` canonical form, so do not reformat it.

### 3. Commit and push

```sh
git commit -m "New App: me.onetincan.grunt"
git push -u origin me.onetincan.grunt
```

### 4. Open the MR

```sh
glab mr create \
  --title "New App: me.onetincan.grunt" \
  --label "New App" \
  --description-file /path/to/grunt/fdroid/MR-DESCRIPTION.md
```

Or open the MR in the web UI and paste the description below.

## MR description

The text to use is in [`MR-DESCRIPTION.md`](MR-DESCRIPTION.md), kept separate so
it can be pasted without editing.

## Verify your GitLab account first

`fdroiddata`'s pipeline fails immediately, before it reads the metadata, if the
GitLab account is unverified. The failure looks like a CI problem with the
submission and is not: it is an account gate.

An unverified account produced a failed pipeline when this was first attempted,
with the metadata itself passing every local check. If the pipeline is red
straight away, check the account before debugging the submission.

## Things a reviewer will probably ask

**"Why is the repository AGPL in one directory and MIT in another?"**
`gruntd/` (the app) is MIT and has no copyleft dependency. `grunt/` (the Linux
daemon) is AGPL-3.0 because it links `soft-fido2-transport`, which is AGPL. Only
the app is submitted. `LICENSING.md` in the repository explains the split.

**"Why does the app listen on a port?"**
It is the server side of the protocol. The laptop daemon dials the phone over
the user's own network. The app makes no outbound connections at all.

**"Isn't this `NonFreeNet` because of Tailscale?"**
No. Tailscale is one way the two ends reach each other and is not required: any
WireGuard mesh, or a plain LAN, works identically. The daemon address is
configurable in the app, so there is no dependency on a particular service.

**"What about the cleartext traffic finding?"**
Expected and documented in `MaintainerNotes`. The app is the server side, so
`android:usesCleartextTraffic` does not apply to it: that flag governs outgoing
client requests and the app makes none. The daemon dials, and it is outside this
submission.

## After the MR

Timeline is roughly 24 to 48 hours from merge to the app appearing in the
repository. Builds are batched rather than scheduled.

## Reproducing the checks locally

None of this is obvious, so it is written down.

```sh
python3 -m venv /tmp/opencode/fdroid-venv
/tmp/opencode/fdroid-venv/bin/pip install fdroidserver

git clone --depth 1 --filter=blob:none --sparse \
  https://gitlab.com/fdroid/fdroiddata.git /tmp/opencode/fdroiddata
cd /tmp/opencode/fdroiddata
git sparse-checkout set config tools templates

mkdir -p metadata
cp <repo>/fdroid/me.onetincan.grunt.yml metadata/

export PATH="/tmp/opencode/fdroid-venv/bin:$PATH"
export ANDROID_HOME="$HOME/android-sdk"

fdroid lint me.onetincan.grunt
fdroid rewritemeta me.onetincan.grunt

# Then build a release APK and scan it.
fdroid scanner --exit-code <path-to-release.apk>
```

Two things that look like failures and are not:

- **`fdroid lint` reporting every category as invalid.** A minimal checkout has
  no `config/` directory, and lint reports a missing config as a validation
  error rather than as a setup error. The sparse-checkout above fixes it.
- **`fdroid scanner` needing `ANDROID_HOME`.** Without it, it fails with a
  Python stack trace rather than a message.
