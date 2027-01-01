#!/bin/bash
set -euo pipefail
# script here: compile and run gruntd's plain-JVM tests with a standalone kotlinc, no Gradle
#
# Verifies the Android-free logic (CBOR, CTAP2 dispatch, credential storage)
# before an Android SDK exists. Compiles app/src/test/ and runs the @Test
# methods reflectively, so the test files are the single source of truth.
#
# Files with Android imports (StrongBoxKeys.kt, MainActivity.kt,
# GruntTransportService.kt) are excluded, and so are the tests that need them.
#
# Usage:  ./verify-kotlin.sh [path-to-kotlinc-dist]
# Default kotlinc location: /tmp/opencode/kotlinc-dist

DIST="${1:-/tmp/opencode/kotlinc-dist}"
KOTLINC="$DIST/kotlinc/bin/kotlinc"
KOTLIN_STDLIB="$DIST/kotlinc/lib/kotlin-stdlib.jar"
# JUnit 4 is needed for org.junit.Test, which the test files import so that
# Gradle can discover them. The runner here does not use JUnit; it just needs
# the annotation on the classpath.
JUNIT="${JUNIT_JAR:-/tmp/opencode/junit.jar}"
HAMCREST="${HAMCREST_JAR:-/tmp/opencode/hamcrest.jar}"

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MAIN="$HERE/app/src/main/kotlin/me/onetincan/grunt"
TEST="$HERE/app/src/test/kotlin/me/onetincan/grunt"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

if [[ ! -x "$KOTLINC" ]]; then
  cat >&2 <<'MSG'
kotlinc not found. Download a standalone compiler:
  curl -L -o /tmp/kotlin.zip \
    https://github.com/JetBrains/kotlin/releases/download/v2.1.0/kotlin-compiler-2.1.0.zip
  unzip -q /tmp/kotlin.zip -d /tmp/opencode/kotlinc-dist
MSG
  exit 1
fi

# Kotlin 2.x needs a JDK it understands. 21 is known good; 25 is not.
if [[ -d /usr/lib/jvm/java-21-openjdk-amd64 ]]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# Android-free sources. Adding a file here is the explicit statement that it has
# no Android imports; the script fails loudly if that stops being true.
SOURCES=(
  "$MAIN/Cbor.kt"
  "$MAIN/CoseKey.kt"
  "$MAIN/Ctap2Core.kt"
  "$MAIN/Ctap2Messages.kt"
  "$MAIN/AuthenticatorData.kt"
  "$MAIN/CredentialKeys.kt"
  "$MAIN/CredentialStore.kt"
  "$MAIN/CredentialCodec.kt"
  "$MAIN/PayloadCipher.kt"
  "$MAIN/EncryptedFileCredentialStore.kt"
  "$MAIN/ApprovalGate.kt"
)

echo "== compiling ${#SOURCES[@]} main sources =="
OUT="$("$KOTLINC" "${SOURCES[@]}" -d "$WORK/app.jar" 2>&1 | grep -v '^WARNING' || true)"
if [[ -n "$OUT" ]]; then echo "$OUT"; fi
[[ -f "$WORK/app.jar" ]] || { echo "main sources failed to compile" >&2; exit 1; }
echo "   ok"

echo "== compiling tests =="
TESTS=()
# Tests that need Android or the generated gRPC/protobuf classpath are excluded
# here; they run under Gradle. See the header comment.
for f in "$TEST"/*.kt; do
  case "$(basename "$f")" in
    GruntTransportServiceTest.kt) continue ;;
  esac
  TESTS+=("$f")
done
OUT="$("$KOTLINC" "${TESTS[@]}" -cp "$WORK/app.jar:$JUNIT:$HAMCREST" \
  -d "$WORK/tests.jar" 2>&1 | grep -v '^WARNING' || true)"
if [[ -n "$OUT" ]]; then echo "$OUT"; fi
[[ -f "$WORK/tests.jar" ]] || { echo "tests failed to compile" >&2; exit 1; }
echo "   ok"

echo "== compiling the runner =="
OUT="$("$KOTLINC" "$HERE/tests/Verify.kt" -cp "$WORK/app.jar:$WORK/tests.jar:$JUNIT:$HAMCREST" \
  -d "$WORK/verify.jar" 2>&1 | grep -v '^WARNING' || true)"
if [[ -n "$OUT" ]]; then echo "$OUT"; fi
[[ -f "$WORK/verify.jar" ]] || { echo "runner failed to compile" >&2; exit 1; }
echo "   ok"

echo
java -cp "$WORK/verify.jar:$WORK/tests.jar:$WORK/app.jar:$KOTLIN_STDLIB:$JUNIT:$HAMCREST" VerifyKt

# bye!!
