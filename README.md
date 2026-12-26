# Lenswright for Android

AI tools that run in your phone: turn speech into text, read text from pictures,
create and enlarge images, read text aloud and chat with a model. After you
download a model, the tools work without the internet.

Version **0.9.3** · [Download](https://github.com/DracieVajko/lenswright-android/releases/latest) ·
[What changed](CHANGELOG.md) · [Lenswright for PC](https://github.com/DracieVajko/lenswright-pc)

<p>
<img src="docs/showcase/home-light.png" width="24%" alt="Home screen, light theme">
<img src="docs/showcase/create-dark.png" width="24%" alt="Creating an image, dark theme">
<img src="docs/showcase/transcribe-light.png" width="24%" alt="Speech to text, light theme">
<img src="docs/showcase/settings-dark.png" width="24%" alt="Settings, dark theme">
</p>

The pictures are drawn from the app's own code during automated tests, not
photographed on a phone.

## What it does

| Tool | In the phone | Needs a PC |
|---|---|---|
| Speech to text and subtitles | yes | |
| Text from a picture, picture description | yes | |
| Create, edit, extend and colour pictures | yes, slowly | faster there |
| Enlarge pictures | yes | |
| Read text aloud | yes | |
| Chat with a model and documents | yes | |
| Convert sound, video and pictures | yes | |
| 3D models and Blender | | yes |

The app contains no models. You pick them in **Models**; each shows its size
before the download. They range from a few megabytes to several gigabytes.

## Installation

You need Android 10 or newer and a 64-bit ARM processor (`arm64-v8a`), which
nearly all phones from recent years have. For creating pictures and for chat,
8 GB of memory or more is a sensible minimum.

1. On the phone open the
   [latest release](https://github.com/DracieVajko/lenswright-android/releases/latest)
   and download the file ending in `-android.apk`.
2. Open the file. Android asks whether your browser may install apps; allow it.
3. Open Lenswright and tap **Choose a model**.

If you want to check the file, its SHA-256 is in the `.sha256` file next to it.

### Update

From version 0.9.3: **Settings → Updates → Check for a new version**. The app
checks that the file is complete and signed by the same author, and Android asks
you to confirm.

From 0.9.2 or older: download the new APK and open it as above. Models, files and
settings stay. If Android reports a conflict with an existing package, the
installed app was signed with a different key (a test build). Save your files
first, then uninstall it, because uninstalling deletes the app's data.

### Uninstall

Hold the icon and choose **Uninstall**. This deletes downloaded models and all
files kept in the app. Save what you want to keep first: **Files → select →
Save or Share**.

## What it asks for

| Permission | When and why |
|---|---|
| Microphone | when you start recording |
| Notifications | progress of long work, a new version |
| Recording of the screen's sound | only for a transcript of other apps; Android asks every time |
| Battery without limits | optional, so Android does not stop long work |
| Installing apps | only when you install an update from the app |
| Start after the phone turns on | only if you set the server to start by itself; off by default |

It does not ask for your location, contacts, or access to all files. You pick
each file yourself.

## What leaves the phone

Nothing you create, by default. The app connects to the internet for:

- downloading models (Hugging Face and GitHub) when you ask;
- checking for updates (GitHub) when you ask, or daily if you turn it on;
- your PC, if you add one;
- an online AI service that edits transcripts, if you set one up. It then
  receives the text of the transcripts you choose to edit.

There are no ads, accounts or usage tracking.

## Use with a PC

1. Start Lenswright on the PC and set an access code there.
2. In the phone open **Settings → Connection to a PC**, add the address (for
   example `http://192.168.1.20:8101`) and the code, and tap **Test the connection**.
3. In **Where the work runs** choose the phone, the PC, or automatic.

Both devices must be on the same network. The connection is not encrypted, so
use it at home or through a VPN such as Tailscale, not on public Wi-Fi.

## Known limits

- Creating one picture in the phone takes from tens of seconds to minutes,
  depending on the phone and size.
- A model larger than the free memory does not load. The app says so first.
- Some brands (Xiaomi, Huawei, Samsung and others) stop apps in the background.
  For long work allow autostart and turn off battery limits; Settings leads you there.
- Transcripts, descriptions and answers contain mistakes. Check what matters.
- A few models are marked as needing an engine the app does not contain yet. They
  can be downloaded but not used.
- Version 0.9.3 was tested automatically, not yet on a real phone. The
  [checklist](docs/PHONE-CHECKLIST.md) lists what still needs one.

## For developers

The app runs a server with an OpenAI-compatible interface on port 8101. Without
an access code it answers only to the phone itself; with one, other devices send
`Authorization: Bearer <code>`. See [the API overview](android/README.md) and
[the security model](.github/SECURITY.md).

```bash
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

You need JDK 17, Android SDK 34, NDK r27 and the native sources, which
`android/tools/fetch_third_party.ps1`, `fetch_ncnn.ps1` and
`fetch_sherpa_onnx.ps1` download.

| Document | Content |
|---|---|
| [android/README.md](android/README.md) | structure, models, API |
| [android/docs/ENGINES.md](android/docs/ENGINES.md) | engines and their state |
| [android/docs/MODELS.md](android/docs/MODELS.md) | models and whether they work |
| [android/docs/RELEASE.md](android/docs/RELEASE.md) | how a release is made |
| [docs/UI.md](docs/UI.md) | screens, colours, components |
| [docs/LOCALIZATION.md](docs/LOCALIZATION.md) | translations |
| [AGENTS.md](AGENTS.md) | rules for contributors |

`shared/` holds the API contract used by both editions; check it with
`python shared/tools/parity_check.py --pc <lenswright-pc> --android .`

## Licence

[MIT](LICENSE). Models and bundled engines keep their own licences, see
[THIRD-PARTY-NOTICES](android/THIRD-PARTY-NOTICES.md).
