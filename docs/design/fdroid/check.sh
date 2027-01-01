#!/bin/bash
set -euo pipefail
# script here: run F-Droid's own tooling against this app, locally
#
# Checks the metadata and scans a release APK with the same tools their CI uses,
# so a problem is found here rather than in a merge request.
#
# Usage:
#   ./fdroid/check.sh            build, scan, lint
#   ./fdroid/check.sh --no-build reuse the existing release APK
#
# Needs a venv with fdroidserver and the Android SDK. See SUBMITTING.md
# beside this script for the setup, which is not obvious.

# Three levels up: docs/design/fdroid -> docs/design -> docs -> repo root.
# This was two when the script lived in fdroid/ at the root, and moving it here
# silently broke the path until it was run.
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
VENV="${FDROID_VENV:-/tmp/opencode/fdroid-venv}"
FDROIDDATA="${FDROIDDATA:-/tmp/opencode/fdroiddata}"
APPID="me.onetincan.grunt"
METADATA="$REPO_ROOT/docs/design/fdroid/$APPID.yml"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"

step()  { printf '\n\033[38;5;111m==>\033[0m %s\n' "$*"; }
ok()    { printf '    \033[38;5;114m✓\033[0m %s\n' "$*"; }
warn()  { printf '    \033[38;5;179m!\033[0m %s\n' "$*"; }
die()   { printf '\n\033[38;5;203mError:\033[0m %s\n' "$*" >&2; exit 1; }

command -v "$VENV/bin/fdroid" >/dev/null 2>&1 \
  || die "no fdroidserver at $VENV. See fdroid/SUBMITTING.md for the setup."
[[ -d "$FDROIDDATA/metadata" ]] \
  || die "no fdroiddata checkout at $FDROIDDATA. See docs/design/fdroid/SUBMITTING.md."
[[ -f "$METADATA" ]] || die "no metadata at $METADATA"
[[ -d "$ANDROID_HOME" ]] || die "no Android SDK at $ANDROID_HOME"

FAILED=0

# ------------------------------------------------------------------ metadata

step "Metadata: lint"
cp "$METADATA" "$FDROIDDATA/metadata/"

# Lint's own exit status, not a pipeline's. An earlier version piped the output
# through grep to hide the apksigner line, which meant the test read grep's
# status: grep exits 1 on no matches, so a clean run was reported as a failure.
# The output is captured and filtered for display instead.
if (cd "$FDROIDDATA" && "$VENV/bin/fdroid" lint "$APPID") >/tmp/opencode/lint.log 2>&1; then
  ok "no findings"
else
  warn "lint reported something:"
  grep -vE "apksigner|^$" /tmp/opencode/lint.log | head -20
  FAILED=1
fi

# Their CI runs this with `git diff --exit-code`, so a diff is a failed build.
step "Metadata: canonical format"
cp "$FDROIDDATA/metadata/$APPID.yml" /tmp/opencode/rewrite-before.yml
(cd "$FDROIDDATA" && "$VENV/bin/fdroid" rewritemeta "$APPID" >/dev/null 2>&1)
if diff -q /tmp/opencode/rewrite-before.yml "$FDROIDDATA/metadata/$APPID.yml" >/dev/null; then
  ok "rewritemeta produces no diff"
else
  warn "rewritemeta would reformat the file, which fails their CI"
  diff /tmp/opencode/rewrite-before.yml "$FDROIDDATA/metadata/$APPID.yml" | head -20
  FAILED=1
fi

# ----------------------------------------------------------------- APK scan

APK="$REPO_ROOT/gruntd/app/build/outputs/apk/release/app-release-unsigned.apk"

if [[ "${1:-}" != "--no-build" ]]; then
  step "Building a release APK"
  (cd "$REPO_ROOT" && ./gruntd/build.sh :app:assembleRelease 2>&1 | tail -2)
fi

[[ -f "$APK" ]] || die "no release APK at $APK; run without --no-build"

step "Scanning the release APK"
# The signature database check. A non-zero exit here is what fails their build.
if "$VENV/bin/fdroid" scanner --exit-code "$APK" >/tmp/opencode/scan.log 2>&1; then
  ok "exit 0, no non-free classes matched"
else
  warn "scanner found something:"
  grep -vE "apksigner|Scanning|Using " /tmp/opencode/scan.log | head -20
  FAILED=1
fi

# --------------------------------------------------------------------- done

printf '\n'
if [[ "$FAILED" -eq 0 ]]; then
  printf '\033[38;5;114mAll F-Droid checks passed.\033[0m\n\n'
  printf '  Next: file the MR. See SUBMITTING.md beside this script.\n\n'
else
  printf '\033[38;5;203mSomething failed; see above.\033[0m\n\n'
  exit 1
fi

# bye!!
