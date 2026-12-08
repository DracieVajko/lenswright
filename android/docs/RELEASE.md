# Android release and signing

## Version

Two places must agree:

- `VERSION` (repository root)
- `versionCode` / `versionName` in `android/app/build.gradle.kts`

`versionCode` must increase for every published APK or Android refuses the
update.

## Signing key

- Keystore: `C:\RandallPC\lenswright-keys\lenswright-release.jks` (outside the
  repository).
- Credentials: `android/keystore.properties` (git-ignored) or the matching
  `LENSWRIGHT_KEYSTORE_*` environment variables / GitHub secrets.
- Certificate SHA-256:
  `4adbef813f13fa25ebc335970a182905635aefefbf8ca1160f08a4aa0016f613`

**Back up the keystore and its passwords.** Losing them means the app can never
be updated under the same package id.

## Build

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease

# verify the signature
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\<ver>\apksigner.bat" verify --print-certs `
  app\build\outputs\apk\release\app-release.apk
```

The release output is `app/build/outputs/apk/release/app-release.apk`.

## Test before publishing

```powershell
# full device suite (installs and starts the app)
python tests\verify_device.py --apk app\build\outputs\apk\release\app-release.apk --speech speech.wav

# client-only suite against a running endpoint (LAN or adb forward)
python tests\test_pc_client.py --base http://<phone-ip>:8101 --speech speech.wav

# golden image regression
python tests\test_golden_images.py --base http://<phone-ip>:8101
```

## Publish

```powershell
git tag vX.Y.Z
git push origin vX.Y.Z
gh release create vX.Y.Z app\build\outputs\apk\release\app-release.apk `
  --title "Lenswright X.Y.Z (Android)" --notes-file notes.md
```

The GitHub release workflow is manual (`workflow_dispatch`) so a tag does not
overwrite a locally verified APK.

## FFmpeg (LGPL) obligations

The optional FFmpeg engine is an LGPL-2.1 build packaged as
`libffmpeg.so`. When distributing an APK that contains it:

1. State clearly that FFmpeg is included under LGPL-2.1 and link
   `android/THIRD-PARTY-NOTICES.md` (also in the APK download page).
2. Include the LGPL-2.1 text and FFmpeg copyright notices.
3. Provide the corresponding FFmpeg source for the exact version, or a valid
   written offer: https://ffmpeg.org/download.html plus the build project
   https://github.com/hzw1199/Android-FFmpeg-Prebuilt.
4. Keep the library replaceable: it is a separate file in `jniLibs`, not
   statically linked into Lenswright's own code.
5. Do not add restrictions on the LGPL component. Lenswright's own code stays
   MIT.

No x264/x265 is included (GPL). For H.264/HEVC encoding use the MediaCodec
tools; the LGPL build has VP8/VP9 (hardware) and AAC/FLAC/Opus encoders, and no
MP3 encoder.
