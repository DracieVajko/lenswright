# Android localization

Base language: **English** (`android/app/src/main/res/values/strings.xml`).
The app language is chosen in Settings and applied with
`AppCompatDelegate.setApplicationLocales`.

## Supported locales

| Locale | Folder | Status |
|---|---|---|
| English | `values` | source |
| Slovak | `values-sk` | existing, not re-reviewed |
| Czech | `values-cs` | existing, not re-reviewed |
| German | `values-de` | existing, not re-reviewed |
| Polish | `values-pl` | **draft** machine-written, not native-reviewed |
| Hungarian | `values-hu` | **draft** machine-written, not native-reviewed |
| Ukrainian | `values-uk` | **draft** machine-written, not native-reviewed |
| Spanish | `values-es` | **draft** machine-written, not native-reviewed |
| French | `values-fr` | **draft** machine-written, not native-reviewed |
| Italian | `values-it` | **draft** machine-written, not native-reviewed |

A `draft` translation is complete enough to run and is checked by Android lint
(no missing keys), but its wording has not been reviewed by a native speaker.
Do not present it as reviewed.

## What is translated

UI labels, buttons, titles, hints and server states.

## What is not translated

- `sample_prompts`, `style_colors`, `style_styles`, `style_adjectives` are
  marked `translatable="false"`: they are prompt fragments sent to the image
  model, not interface copy.
- Long technical status lines built in Kotlin (memory numbers, server detail)
  remain English until they are moved to resources.
- Console log messages are English by project rule.

## Rules

- Add every key to `values/strings.xml` first.
- Add the same key to every locale folder or lint fails the build.
- Never put secrets, URLs with tokens or device-specific data in strings.
- Keep placeholders and formatting intact in translations.
