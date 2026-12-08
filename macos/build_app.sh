#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_OUT="$(cd "$ROOT_DIR/.." && pwd)/build"
APP_BUNDLE="$BUILD_OUT/LaPlace List.app"

echo "🔨 Compiling native arm64 Release binary with Swift 6.2 (macOS 26)..."
cd "$ROOT_DIR"
swift build -c release

BIN_PATH="$ROOT_DIR/.build/release/LaPlaceList"
if [[ ! -f "$BIN_PATH" ]]; then
  echo "❌ Compiled binary not found at $BIN_PATH"
  exit 1
fi

echo "📦 Assembling native macOS app bundle: $APP_BUNDLE"
rm -rf "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/MacOS" "$APP_BUNDLE/Contents/Resources" "$APP_BUNDLE/Contents/Library/Sounds"

cp "$BIN_PATH" "$APP_BUNDLE/Contents/MacOS/LaPlaceList"
cp "$ROOT_DIR/Resources/AppIcon.icns" "$APP_BUNDLE/Contents/Resources/AppIcon.icns"
cp "$ROOT_DIR/Resources/Logo.png" "$APP_BUNDLE/Contents/Resources/Logo.png"
cp "$ROOT_DIR/Resources/favicon.svg" "$APP_BUNDLE/Contents/Resources/favicon.svg"
cp "$ROOT_DIR/Resources/LaPlaceReminder.aiff" "$APP_BUNDLE/Contents/Resources/LaPlaceReminder.aiff"
cp "$ROOT_DIR/Resources/LaPlaceReminder.aiff" "$APP_BUNDLE/Contents/Library/Sounds/LaPlaceReminder.aiff"

cat > "$APP_BUNDLE/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleDevelopmentRegion</key>
  <string>zh_CN</string>
  <key>CFBundleDisplayName</key>
  <string>LaPlace List</string>
  <key>CFBundleExecutable</key>
  <string>LaPlaceList</string>
  <key>CFBundleIconFile</key>
  <string>AppIcon</string>
  <key>CFBundleIdentifier</key>
  <string>com.laplacelist.macos</string>
  <key>CFBundleInfoDictionaryVersion</key>
  <string>6.0</string>
  <key>CFBundleName</key>
  <string>LaPlace List</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>CFBundleShortVersionString</key>
  <string>3.0.0</string>
  <key>CFBundleVersion</key>
  <string>300</string>
  <key>CFBundleURLTypes</key>
  <array>
    <dict>
      <key>CFBundleTypeRole</key>
      <string>Editor</string>
      <key>CFBundleURLName</key>
      <string>com.laplace.list</string>
      <key>CFBundleURLSchemes</key>
      <array>
        <string>laplace-list</string>
      </array>
    </dict>
  </array>
  <key>LSMinimumSystemVersion</key>
  <string>26.0</string>
  <key>NSHighResolutionCapable</key>
  <true/>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key>
    <true/>
  </dict>
</dict>
</plist>
PLIST

codesign --force --deep --sign - "$APP_BUNDLE" >/dev/null 2>&1 || true

echo "✅ Native macOS app ready: $APP_BUNDLE"
du -sh "$APP_BUNDLE"
