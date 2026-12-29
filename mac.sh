#!/bin/bash
set -eu
cd "$(dirname "$0")"
VERSION="$(sed -n 's/^version[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' Cargo.toml | head -n1)"
if [ -z "$VERSION" ]; then
  echo "Failed to read version from Cargo.toml" >&2
  exit 1
fi
ARCH="$(uname -m)"
DEST=${DEST:-out/微镜.app}
DMG_ONLY=0
if [[ "${1:-}" == "--dmg-only" ]]; then
  DMG_ONLY=1
fi

if [[ $DMG_ONLY -eq 0 ]]; then
  cargo build --release --bin loupe
  APP="$DEST/Contents"
  mkdir -p "$APP/MacOS" "$APP/Resources"
  cp target/release/loupe "$APP/MacOS/loupe"
  strip "$APP/MacOS/loupe"
  cat > "$APP/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>NSLocalNetworkUsageDescription</key><string>通过本地网络接收已配对手机的相机画面。</string>
<key>CFBundleIconFile</key><string>Loupe.icns</string>
<key>CFBundleName</key><string>微镜</string>
<key>CFBundleIdentifier</key><string>dev.cat.loupe</string>
<key>CFBundleExecutable</key><string>loupe</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>${VERSION}</string>
<key>NSHighResolutionCapable</key><true/>
</dict></plist>
PLIST
  cp Loupe.icns "$APP/Resources/"
  codesign --force -s - "$DEST"
fi
codesign --verify --deep --strict "$DEST"

DMG_NAME="Loupe-${VERSION}-macOS-${ARCH}.dmg"
DMG_OUT="out/${DMG_NAME}"
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
cp -R "$DEST" "$STAGE/微镜.app"
ln -s /Applications "$STAGE/Applications"
rm -f "$DMG_OUT" "${DMG_OUT}.sha256"
for attempt in 1 2 3; do
  if hdiutil create -volname "微镜 ${VERSION}" -srcfolder "$STAGE" -ov -format UDZO "$DMG_OUT" >/dev/null; then
    break
  fi
  if [ "$attempt" -eq 3 ]; then
    echo "hdiutil create failed after 3 attempts" >&2
    exit 1
  fi
  sleep 2
done
(cd out && shasum -a 256 "$DMG_NAME" > "${DMG_NAME}.sha256")
echo "Built: ${DMG_OUT}"
cat "${DMG_OUT}.sha256"
