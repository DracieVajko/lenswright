#!/usr/bin/env bash
# Build and publish the Lenswright Android APK.
#
#   scripts/release.sh            build only
#   scripts/release.sh --upload   build and upload to GitHub Releases (needs gh)
#
# Artifact (dist/, never committed):
#   Lenswright-<ver>-android.apk   (signed release build)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
VERSION="$(tr -d ' \r\n' < VERSION 2>/dev/null || echo 0.9.2)"
UPLOAD=0
[ "${1:-}" = "--upload" ] && UPLOAD=1
JAVA_HOME_17="${JAVA_HOME_17:-C:/Program Files/Microsoft/jdk-17.0.21.103-hotspot}"
mkdir -p dist

echo "== Lenswright Android $VERSION =="
(cd android && JAVA_HOME="$JAVA_HOME_17" ./gradlew assembleRelease -q)
cp android/app/build/outputs/apk/release/app-release.apk "dist/Lenswright-$VERSION-android.apk"

SIGNER="${ANDROID_SDK_ROOT:-$HOME/AppData/Local/Android/Sdk}/build-tools/34.0.0/apksigner.bat"
if [ -f "$SIGNER" ]; then
  JAVA_HOME="$JAVA_HOME_17" cmd //c "$(cygpath -w "$SIGNER") verify --print-certs "$(cygpath -w "dist/Lenswright-$VERSION-android.apk")" 2>/dev/null | head -1 || true
fi

ls -la dist/

if [ "$UPLOAD" = 1 ]; then
  command -v gh >/dev/null || { echo "gh CLI not found - cannot upload"; exit 1; }
  TAG="android-v$VERSION"
  gh release view "$TAG" >/dev/null 2>&1 || gh release create "$TAG" --title "Lenswright Android $VERSION" --notes "Android release $VERSION"
  gh release upload "$TAG" dist/* --clobber
  echo "uploaded to GitHub Release $TAG"
fi