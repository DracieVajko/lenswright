# Interface

`MainActivity` hosts 13 screens; each has a layout `res/layout/screen_*.xml` and
a class `*Screen.kt`. The chat is a separate activity, `LocalLlmActivity`.

| Screen | Class |
|---|---|
| Home | `HomeScreen` |
| Create | `GenerateScreen` |
| Speech to text, video | `TranscribeScreen`, `VideoScreen` |
| Read, enlarge, edit | `ImageScreens` |
| Tools, voice | `ToolsScreen`, `VoiceScreen` |
| Files, models | `OutputsScreen`, `ModelsScreen` |
| Settings, tasks | `SettingsScreen`, `TasksScreen` |

The bottom bar holds Home, up to three or four screens the user pins, and
**More**, which lists everything. Back goes to Home, then closes the app.

## Rules

- Colours only from `values/colors.xml` and `values-night/colors.xml`
  (`lenswright_*`). `ResourceFilesTest` checks contrast of at least 4.5:1 in both.
- Spacing and text sizes only from `dimens.xml` and the `Lenswright*` styles.
- Touch targets of at least 48 dp; every icon button has a description.
- Animations are short and stop when the system turns animations off.
- All text comes from resources, in English and Slovak.

`ScreensTest` draws every screen in light Slovak, dark English, at a font size of
200 % and on a tablet. Save the pictures with
`./gradlew :app:testDebugUnitTest -PscreenshotDir=/some/folder`; CI attaches them
to every run.
