# Android release and signing

## Version

Two places must agree:

- `VERSION` (repository root)
- `versionCode` / `versionName` in `android/app/build.gradle.kts`

`versionCode` must increase for every published APK or Android refuses the
update.

## Signing key

- Keystore: `<keys-dir>/lenswright-release.jks` (outside the
  repository).
- Credentials: `android/keystore.properties` (git-ignored) or the matching
  `LENSWRIGHT_KEYSTORE_*` environment variables / GitHub secrets.
- Certificate SHA-256:
  `4adbef813f13fa25ebc335970a182905635aefefbf8ca1160f08a4aa0016f613`

**Back up the keystore and its passwords.** Losing them means the app can never
be updated under the same package id.

## Publish

1. Raise `VERSION`, `versionName` and `versionCode`; write a `CHANGELOG.md`
   section `## <VERSION>`. The app shows it to users as the release notes.
2. Optional rehearsal: run the **Release** workflow by hand on GitHub. It builds,
   signs and checks everything but publishes nothing.
3. Tag and push:

   ```bash
   git tag android-v<VERSION>
   git push origin android-v<VERSION>
   ```

The workflow publishes `Lenswright-<VERSION>-android.apk` and its `.sha256`. It
stops when a signing secret is missing, the tag and version differ, the
certificate is not the one above, `versionCode` did not grow, or a native library
of the previous release is missing. There is no fallback to a debug key.

Secrets: `LENSWRIGHT_KEYSTORE_BASE64`, `LENSWRIGHT_KEYSTORE_PASSWORD`,
`LENSWRIGHT_KEY_ALIAS`, `LENSWRIGHT_KEY_PASSWORD`.

Five engines are built by hand and are not in git. The workflow takes them from
the published 0.9.2 APK and compares them with the hashes in
`runtime_catalog.json` (`scripts/restore_engines.py`). To replace one, publish it
first and update both.

`scripts/release.sh` makes the same signed APK locally with
`android/keystore.properties`. Before publishing, go through
[the phone checklist](../../docs/PHONE-CHECKLIST.md).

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
