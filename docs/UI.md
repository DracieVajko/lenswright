# Lenswright Android - user interfaces

The Android repository has one user-facing app and one embedded server.

| Surface | Where it lives | How to open | What it is for |
|---|---|---|---|
| **Android app** | `android/app` (`MainActivity`, `activity_main.xml`) | install the APK / build with Gradle | 13 workspaces: Overview, Generate, Transcribe, Video, Upscale, Caption, Edit + Inpaint, Tools + 3D, Voice, Outputs, Models, Settings, Tasks |
| **Embedded API server** | `android/app/.../ApiServer.kt` (Ktor) | starts with the app on `:8101` | The same Lenswright API for other devices; loopback-only until a bearer token is configured |
| **PC forwarding** | `AppConfig.activeBaseUrl()` | Settings -> PC server URL | Sends PC-only work (Blender, 3D/CAD, FFmpeg) to a PC server |

There is no WebUI on Android - the native UI is the client.

## Navigation

Five-item bottom bar: Home, Create, Media, Tools, More. More opens a sheet
with every workspace. The old 13-item drawer and horizontal tab strip are
retired (kept hidden for state compatibility).

## Screenshots

The phone frames below are the OpenDesign preview of the Android UI. A live
device screenshot was not possible in this run: `adb devices` showed the phone
as `unauthorized`.

Overview:

![Android UI overview](showcase/android-ui-overview.png)

Tools + 3D:

![Android UI tools](showcase/android-ui-tools.png)

## Showcase animation

![Lenswright Android showcase](showcase/showcase-android.gif)

## Notes

- Models and engine libraries are downloaded on demand; nothing heavy is
  bundled with the base APK.
- The design preview shows the intended UI; the actual app uses the same
  navigation and palette.
