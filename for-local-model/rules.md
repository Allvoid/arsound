# Rules

## Compatibility

- String references in Kotlin patches call Java extension methods by exact signature. Update the caller and callee together and verify the patch against the target SoundCloud build.
- When renaming manifest components or preference keys, update all references and migrate existing data.
- Prefer the helpers in shared/ for localization, dimensions, reflection, resource lookup and dialogs.
- Choose a switch, enum or interface based on the complexity of the dispatch.

## Implementation
- Small classes, one job, short Javadoc saying who calls it.
- UI text: Russian first via `Lang.text("ru", "en")`.
- Pure logic in Android-free classes + JUnit 4 test.
- Settings: key+default once in `settings/BoolSettings`; screen = one `*Screen` class; rows via `SettingsUi`.
- Screen lifecycle reactions: register in `update/ScreenHooks` (order matters).
- Kotlin hooks: reuse `PAT/misc/hooks` (`insertGuard` + `GuardExit`).

Build/test (Windows):
- Unit tests: `gradlew :extensions:arsound:testDebugUnitTest`
- Build + patch + install: `build-and-install.cmd phone arm64` (or `emu`). Start with each root error and check the remaining independent failures.
- Target SoundCloud version: `SOUNDCLOUD_VERSION` in `PAT/misc/SoundCloudTarget.kt`. Obfuscated names belong to it.
