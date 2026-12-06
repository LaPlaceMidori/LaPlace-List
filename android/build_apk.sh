#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

if [[ -z "${JAVA_HOME:-}" && -d "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" ]]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
fi
if [[ -z "${ANDROID_HOME:-}" && -d "/opt/homebrew/share/android-commandlinetools" ]]; then
  export ANDROID_HOME="/opt/homebrew/share/android-commandlinetools"
fi
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"

cd "$SCRIPT_DIR"
echo "🧪 Running Android JVM Unit Tests..."
./gradlew testDebugUnitTest --no-daemon

echo "🔨 Compiling native Android APK (Release signed with debug keystore for direct sideloading)..."
./gradlew assembleRelease --no-daemon

mkdir -p "$ROOT_DIR/build"
cp "$SCRIPT_DIR/app/build/outputs/apk/release/app-release.apk" "$ROOT_DIR/build/LaPlace-List-Android.apk"
echo "✅ Native Android APK ready: $ROOT_DIR/build/LaPlace-List-Android.apk"
ls -lh "$ROOT_DIR/build/LaPlace-List-Android.apk"
