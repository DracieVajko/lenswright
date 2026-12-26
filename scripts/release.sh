#!/usr/bin/env bash
# Build the signed APK on this computer and run the same checks as the release
# workflow. Publishing happens only in GitHub Actions, by pushing a tag:
#   git tag android-v<VERSION> && git push origin android-v<VERSION>
#
# Needs android/keystore.properties and dist/Lenswright-0.9.2-android.apk.
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION="$(tr -d ' \r\n' < VERSION)"
PREVIOUS=dist/Lenswright-0.9.2-android.apk
python scripts/restore_engines.py "$PREVIOUS"
(cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PrequireReleaseKey=true)
cp android/app/build/outputs/apk/release/app-release.apk "dist/Lenswright-$VERSION-android.apk"
python scripts/check_release_apk.py --apk "dist/Lenswright-$VERSION-android.apk" --previous "$PREVIOUS"
(cd dist && sha256sum "Lenswright-$VERSION-android.apk" | tee "Lenswright-$VERSION-android.apk.sha256")
