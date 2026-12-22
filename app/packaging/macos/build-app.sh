#!/bin/sh
# Builds Audio Stems.app and Audio-Stems.dmg on a Mac (the release workflow runs it):
#   sh build-app.sh <folder with the release's files> <version> <output folder>
# Signed with the Developer ID and notarized when MACOS_CERTIFICATE_P12 (base64), MACOS_CERTIFICATE_PASSWORD,
# APPLE_ID, APPLE_TEAM_ID and APPLE_APP_PASSWORD are set; signed ad hoc otherwise (macOS then asks the user to allow
# it in System Settings → Privacy & Security).
set -eu
source="$1" version="$2" out="$3"
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
app="$work/Audio Stems.app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$out"

# The launcher for Apple silicon and Intel Macs.
swiftc -O -target arm64-apple-macos12 "$here/launcher.swift" -o "$work/launcher-arm64"
swiftc -O -target x86_64-apple-macos12 "$here/launcher.swift" -o "$work/launcher-x86_64"
lipo -create "$work/launcher-arm64" "$work/launcher-x86_64" -output "$app/Contents/MacOS/Audio Stems"

# The icon, from the 1024 px PNG.
iconset="$work/AppIcon.iconset"
mkdir "$iconset"
for size in 16 32 128 256 512; do
  sips -z $size $size "$source/app/icons/icon.png" --out "$iconset/icon_${size}x${size}.png" >/dev/null
  double=$((size * 2))
  sips -z $double $double "$source/app/icons/icon.png" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$app/Contents/Resources/AppIcon.icns"

cat > "$app/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>Audio Stems</string>
  <key>CFBundleDisplayName</key><string>Audio Stems</string>
  <key>CFBundleIdentifier</key><string>io.github.sergeypolevich.audiostems.desktop</string>
  <key>CFBundleExecutable</key><string>Audio Stems</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>$version</string>
  <key>CFBundleVersion</key><string>$version</string>
  <key>LSMinimumSystemVersion</key><string>12.0</string>
  <key>LSApplicationCategoryType</key><string>public.app-category.music</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSHumanReadableCopyright</key><string>© Sergey Polevich, MIT License</string>
</dict>
</plist>
EOF
ditto "$source" "$app/Contents/Resources/Audio Stems"
xattr -cr "$app" # codesign refuses extended attributes («resource fork, Finder information, or similar detritus»)

identity="-"
if [ -n "${MACOS_CERTIFICATE_P12:-}" ]; then
  keychain="$work/signing.keychain-db" password="$(uuidgen)"
  security create-keychain -p "$password" "$keychain"
  security set-keychain-settings -lut 3600 "$keychain"
  security unlock-keychain -p "$password" "$keychain"
  echo "$MACOS_CERTIFICATE_P12" | base64 --decode > "$work/certificate.p12"
  security import "$work/certificate.p12" -k "$keychain" -P "$MACOS_CERTIFICATE_PASSWORD" -T /usr/bin/codesign
  rm "$work/certificate.p12"
  security set-key-partition-list -S apple-tool:,apple: -s -k "$password" "$keychain" >/dev/null
  security list-keychains -d user -s "$keychain" $(security list-keychains -d user | tr -d '"')
  identity="$(security find-identity -v -p codesigning "$keychain" | sed -n 's/.*"\(Developer ID Application:.*\)"/\1/p' | head -1)"
  [ -n "$identity" ] || { echo "No Developer ID Application identity in the certificate" >&2; exit 1; }
  codesign --force --options runtime --timestamp --sign "$identity" "$app"
else
  echo "No Developer ID secrets: the app is signed ad hoc"
  codesign --force --sign - "$app"
fi
codesign --verify --strict --verbose=2 "$app"

# The check: the launcher copies the files to a fresh folder; a copy the in-app updater made newer stays; an older
# copy is replaced.
support="$work/support"
copied="$(AUDIO_STEMS_APP_SUPPORT="$support" "$app/Contents/MacOS/Audio Stems" --prepare-only)"
test -x "$copied/Start MacOS.command"
test "$(tr -d '[:space:]' < "$copied/app/VERSION")" = "$version"
echo 999 > "$copied/app/VERSION"
AUDIO_STEMS_APP_SUPPORT="$support" "$app/Contents/MacOS/Audio Stems" --prepare-only >/dev/null
test "$(tr -d '[:space:]' < "$copied/app/VERSION")" = 999
echo 1 > "$copied/app/VERSION"
AUDIO_STEMS_APP_SUPPORT="$support" "$app/Contents/MacOS/Audio Stems" --prepare-only >/dev/null
test "$(tr -d '[:space:]' < "$copied/app/VERSION")" = "$version"

# The disk image: the app and a link to Applications.
image="$work/image"
mkdir "$image"
ditto "$app" "$image/Audio Stems.app"
ln -s /Applications "$image/Applications"
hdiutil create -quiet -volname "Audio Stems" -srcfolder "$image" -ov -format UDZO "$out/Audio-Stems.dmg"

if [ "$identity" != "-" ]; then
  codesign --force --timestamp --sign "$identity" "$out/Audio-Stems.dmg"
  xcrun notarytool submit "$out/Audio-Stems.dmg" --apple-id "$APPLE_ID" --team-id "$APPLE_TEAM_ID" \
    --password "$APPLE_APP_PASSWORD" --wait
  xcrun stapler staple "$out/Audio-Stems.dmg"
  spctl --assess --type open --context context:primary-signature --verbose "$out/Audio-Stems.dmg"
fi
ls -l "$out/Audio-Stems.dmg"
