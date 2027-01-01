#!/bin/bash
set -euo pipefail
# script here: run the Android build with the environment it needs, so the
# four-variable incantation stops being retyped and cannot drift
#
# Usage:
#   ./build.sh                     test + debug APK
#   ./build.sh :app:assembleRelease
#   ./build.sh :app:testDebugUnitTest --tests '*Ctap2*'
#   ./build.sh --clean
#
# Why this exists: the same invocation was written down in four places and was
# wrong in half of them, because it is four exports, a JDK that is not the
# default on PATH, and a Gradle that lives outside the repo. Every Android check
# paid about nine seconds of JVM and configuration overhead before doing any
# work, and a mistake in the incantation looked like a code failure.
#
# Prefer `verify-kotlin.sh` for anything that does not touch Android APIs: it
# skips Gradle entirely and runs in seconds.

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# JDK 21, not the default on PATH. AGP 8.5 rejects 25, and the failure it
# produces points at the code rather than at the toolchain.
JDK="${GRUNT_JDK:-/usr/lib/jvm/java-21-openjdk-amd64}"
if [[ ! -d "$JDK" ]]; then
    echo "error: JDK not found at $JDK" >&2
    echo "       set GRUNT_JDK to a JDK 21 install" >&2
    exit 1
fi
export JAVA_HOME="$JDK"

ANDROID="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
if [[ ! -d "$ANDROID" ]]; then
    echo "error: Android SDK not found at $ANDROID" >&2
    echo "       set ANDROID_HOME to an SDK with platform 35 and build-tools 35.0.0" >&2
    exit 1
fi
export ANDROID_HOME="$ANDROID"

# IPv6 resolves but is not routable on this machine, so dependency resolution
# hangs rather than failing. This is the fix.
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:--Djava.net.preferIPv4Stack=true}"

# Prefer the project's own wrapper, which is what F-Droid builds with, so a
# local build and a CI build exercise the same Gradle. Fall back to a system
# Gradle only if the wrapper is missing.
if [[ -x "$HERE/gradlew" ]]; then
    GRADLE=("$HERE/gradlew")
else
    GRADLE_BIN="${GRUNT_GRADLE:-$(command -v gradle || true)}"
    if [[ -z "$GRADLE_BIN" ]]; then
        for candidate in /tmp/opencode/gradle-dist/gradle-*/bin/gradle; do
            [[ -x "$candidate" ]] && GRADLE_BIN="$candidate" && break
        done
    fi
    if [[ -z "$GRADLE_BIN" ]]; then
        echo "error: no gradlew and no gradle on PATH" >&2
        echo "       the wrapper should be committed; check gradle/wrapper/" >&2
        exit 1
    fi
    echo "warning: using $GRADLE_BIN, not the project wrapper" >&2
    echo "         F-Droid builds with the wrapper, so this is not CI parity" >&2
    GRADLE=("$GRADLE_BIN")
fi

cd "$HERE"

if [[ "${1:-}" == "--clean" ]]; then
    shift
    echo "==> clean"
    "${GRADLE[@]}" clean --no-daemon
fi

# No arguments means the default pair: run the tests, then build the debug APK.
if [[ $# -eq 0 ]]; then
    set -- :app:testDebugUnitTest :app:assembleDebug
fi

echo "==> ${GRADLE[0]} $*"
"${GRADLE[@]}" "$@" --no-daemon < /dev/null

# bye!!
