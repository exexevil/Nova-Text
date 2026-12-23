#!/usr/bin/env bash
# Reliable NOVA Messages debug APK builder.
# Run from any working directory: bash scripts/build-debug-apk.sh

set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

APP_MODULE="app"
APK_SOURCE="${APP_MODULE}/build/outputs/apk/debug/app-debug.apk"
DIST_DIR="dist"
APK_NAME="NOVA-Messages-debug.apk"
EXPECTED_APPLICATION_ID="com.aistudio.novamessages.xrtkvm"

fail() {
  echo "::error::$1" >&2
  exit 1
}

echo "============================================================"
echo " NOVA Messages — clean Debug APK build"
echo "============================================================"
echo "Repository: $ROOT_DIR"
echo "Java:"
java -version

[[ -f "./gradlew" ]] || fail "Gradle Wrapper script is missing."
[[ -s "gradle/wrapper/gradle-wrapper.jar" ]] || fail "Gradle Wrapper JAR is missing."
[[ -f "gradle/wrapper/gradle-wrapper.properties" ]] || fail "Gradle Wrapper properties are missing."
[[ -f "${APP_MODULE}/build.gradle.kts" ]] || fail "Application Gradle build file is missing."

chmod +x ./gradlew

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$SDK_ROOT" ]] || fail "ANDROID_SDK_ROOT and ANDROID_HOME are both unset."
[[ -d "$SDK_ROOT/platform-tools" ]] || fail "Android platform-tools are not installed."
[[ -d "$SDK_ROOT/platforms/android-37.0" || -d "$SDK_ROOT/platforms/android-37" ]] || fail "Android API 37 platform is not installed."

echo
echo "Gradle wrapper:"
./gradlew --version

echo
echo "Building :${APP_MODULE}:assembleDebug"
# Deliberately build the application variant only. Unit-test compilation and
# lint are separate CI checks and must never prevent APK creation.
./gradlew \
  --no-daemon \
  --stacktrace \
  --console=plain \
  --no-configuration-cache \
  --build-cache \
  --max-workers=2 \
  ":${APP_MODULE}:assembleDebug"

[[ -s "$APK_SOURCE" ]] || fail "Gradle completed but the expected APK was not found: $APK_SOURCE"

echo
echo "Validating generated APK..."
unzip -tq "$APK_SOURCE" >/dev/null || fail "APK archive validation failed."

AAPT2_BIN=""
if [[ -d "$SDK_ROOT/build-tools" ]]; then
  AAPT2_BIN="$(find "$SDK_ROOT/build-tools" -type f -name aapt2 -perm -u+x 2>/dev/null | sort -V | tail -n 1 || true)"
fi

PACKAGE_INFO="Package metadata tool unavailable"
if [[ -n "$AAPT2_BIN" ]]; then
  BADGING="$("$AAPT2_BIN" dump badging "$APK_SOURCE" 2>/dev/null)" || fail "aapt2 could not inspect the generated APK."
  grep -F "package: name='$EXPECTED_APPLICATION_ID'" <<< "$BADGING" >/dev/null || fail "Generated APK has an unexpected application ID."
  PACKAGE_INFO="$(grep -m1 '^package:' <<< "$BADGING" || true)"
  echo "$PACKAGE_INFO"
fi

rm -rf "$DIST_DIR"
mkdir -p "$DIST_DIR"
cp "$APK_SOURCE" "$DIST_DIR/$APK_NAME"

(
  cd "$DIST_DIR"
  sha256sum "$APK_NAME" > "$APK_NAME.sha256"
)

APK_BYTES="$(wc -c < "$DIST_DIR/$APK_NAME" | tr -d ' ')"
APK_SIZE="$(numfmt --to=iec-i --suffix=B "$APK_BYTES" 2>/dev/null || printf '%s bytes' "$APK_BYTES")"
APK_SHA256="$(awk '{print $1}' "$DIST_DIR/$APK_NAME.sha256")"

{
  echo "Application: NOVA Messages"
  echo "Application ID: $EXPECTED_APPLICATION_ID"
  echo "Variant: debug"
  echo "APK: $APK_NAME"
  echo "Size: $APK_SIZE ($APK_BYTES bytes)"
  echo "SHA-256: $APK_SHA256"
  echo "Package metadata: $PACKAGE_INFO"
  echo "Commit: ${GITHUB_SHA:-local}"
} > "$DIST_DIR/BUILD-INFO.txt"

echo
echo "============================================================"
echo " APK BUILD SUCCESSFUL"
echo "============================================================"
echo "APK: $DIST_DIR/$APK_NAME"
echo "Size: $APK_SIZE"
echo "SHA-256: $APK_SHA256"
ls -lh "$DIST_DIR"
