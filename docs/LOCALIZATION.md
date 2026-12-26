# Translations

The app ships **English** (`values`, the source) and **Slovak** (`values-sk`).
Both are complete; `ResourceFilesTest` and lint fail when a text or a placeholder
is missing. The user picks the language in Settings or in Android's own settings
for the app; otherwise it follows the phone.

`values-cs`, `de`, `es`, `fr`, `hu`, `it`, `pl` and `uk` are old machine drafts
that cover only a small part of the texts. They stay for translators and are not
built into the app (`resourceConfigurations` in `android/app/build.gradle.kts`).
To ship one, translate every key, have a native speaker read it, then add the
language there, in `res/xml/locales_config.xml` and in the language setting.

Not translated: the prompt fragments marked `translatable="false"`, because they
go to the image model, and the diagnostic log.
