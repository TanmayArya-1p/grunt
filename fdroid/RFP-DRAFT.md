# RFP draft: me.onetincan.grunt

Drafted against `.gitlab/issue_templates/Default.md` in `fdroid/rfp`, which is
the template an issue gets when opened through the web UI. Paste the body below
into a new issue at https://gitlab.com/fdroid/rfp/issues/new.

**Not filed.** Filing needs Tanmay's explicit go-ahead.

---

## Title

```
me.onetincan.grunt — a passkey authenticator that keeps the keys on your phone
```

## Body

Everything below the line is the issue body. The checklist at the top comes from
their template and the boxes are ticked to match reality; the notes in the
"checked" section explain each tick so a maintainer can verify rather than
trust.

---

* [x] The app complies with the inclusion criteria.
* [x] The app is not already listed in the repo or issue tracker.
* [x] The app has not already been requested.
* [x] The upstream app source code repo contains the app metadata (summary/description/images/changelog) in a Fastlane or Triple-T folder structure.
* [x] The original app author has been notified, and does not oppose the inclusion.
* [ ] Optionally donated to support the maintenance of this app in F-Droid.

### How the checklist was verified

- **Inclusion criteria.** Checked against the policy. MIT licensed, no
  proprietary dependencies, no Google Play Services, Firebase, Crashlytics,
  analytics or ads, and no runtime downloads of executables. `fdroid scanner`
  exits 0 against the release APK.
- **Not already listed or requested.** Searched both the fdroiddata issue
  tracker and the RFP tracker for "grunt" and "onetincan": no matches. The only
  near-hit is "Grunt Ridge", an unrelated game.
- **Fastlane metadata.** In the repository at
  `fastlane/metadata/android/en-US/`, with title, summary, full description,
  changelog keyed to the versionCode, feature graphic and screenshots.

#### APPLICATION ID: me.onetincan.grunt

```yaml
Categories:
 - Security
 - Password & 2FA

License: MIT

AuthorName: Tanmay Arya

SourceCode: https://github.com/TanmayArya-1p/grunt
IssueTracker: https://github.com/TanmayArya-1p/grunt/issues
WebSite: https://grunt.onetincan.me

AutoName: grunt

RepoType: git
Repo: https://github.com/TanmayArya-1p/grunt.git
```

The build recipe is `subdir: gruntd` with the Gradle build, because the
repository also contains the Linux daemon. Complete metadata is ready and
passes `fdroid lint` and `fdroid rewritemeta`:

```
Categories:
  - Password & 2FA
  - Security
License: MIT
AuthorName: Tanmay Arya
SourceCode: https://github.com/TanmayArya-1p/grunt
IssueTracker: https://github.com/TanmayArya-1p/grunt/issues

RepoType: git
Repo: https://github.com/TanmayArya-1p/grunt.git

Builds:
  - versionName: 0.1.0
    versionCode: 1
    commit: v0.1.0
    subdir: gruntd
    gradle:
      - yes

AutoUpdateMode: Version
UpdateCheckMode: Tags
CurrentVersion: 0.1.0
CurrentVersionCode: 1
```

### Why do you want this app added to F-Droid

Most people already own a hardware security key and do not know it. A phone has
a secure element that will not export key material, a biometric sensor the
platform trusts, and a screen the requesting machine cannot draw over.

Existing phone-as-authenticator apps either keep keys in software, where they
can be copied, or require a proprietary service. This one generates credentials
in the Android Keystore with `setUserAuthenticationRequired(true)`, so the
Keystore itself refuses to sign without a fresh biometric authorisation, and
talks to a daemon the user runs on their own machine rather than to any service
of ours.

### Summary

A passkey that lives on your phone, backed by its TEE, for your laptop.

### Description

<p>
grunt turns your phone into a hardware security key for your laptop. Your
passkeys stay on the phone, in its secure hardware, and never leave it.
</p>

<p>
Your laptop gets a virtual FIDO2 device. Websites and SSH see an ordinary
security key. The private keys are on the phone, in the Android Keystore,
backed by the phone's TEE. A signature happens on the phone, after you approve
it, and the key material is never copied off the device.
</p>

<p>
This app is the phone half. The other half is a small daemon you run on your
Linux laptop, which presents the virtual security key and forwards requests to
this app over a network you control.
</p>

<h3>What it does</h3>

<ul>
<li>Stores passkeys and FIDO2 credentials in the phone's hardware-backed
Keystore.</li>
<li>Shows you every request before it is signed: which site, and whether the key
is hardware-bound.</li>
<li>Works for websites (WebAuthn) and for SSH keys.</li>
<li>Approves by fingerprint, by shaking the phone, or automatically. Your
choice, in Settings.</li>
</ul>

<h3>What it does not do</h3>

<ul>
<li>No account. There is nothing to sign up for and no server of ours
involved.</li>
<li>No analytics, tracking, advertisements or crash reporting.</li>
<li>No Google Play Services, no Firebase.</li>
<li>The app makes no outbound network connections at all. It listens, and your
laptop connects to it.</li>
</ul>

<h3>Notes for a packager</h3>

<ul>
<li><b>Split repository.</b> <code>gruntd/</code> is this app and is MIT.
<code>grunt/</code> is a Linux daemon and is AGPL-3.0, because it links
<code>soft-fido2-transport</code>. Only the app is submitted here, and it has no
copyleft dependency.</li>
<li><b>No anti-features apply.</b> The app talks to a daemon the user runs on
their own hardware, and the address is configurable, so this is not
<code>NonFreeNet</code> or <code>TetheredNet</code>. Reasoned through in the
repository's <code>LICENSING.md</code>.</li>
<li><b>Cleartext traffic</b> will be reported by <code>check apk</code> and is
expected. The app is the server side, so
<code>android:usesCleartextTraffic</code> does not apply to it: that flag
governs outgoing client requests, and there are none.</li>
</ul>
