# For local model (read first)

Arsound = ReVanced patches for SoundCloud Android. Kotlin patches inject calls; Java extension does the work.

Files here (short on purpose):
- `rules.md` — compatibility notes, build and test commands.
- `code-map.md` — package -> purpose -> start file.
- `downloads.md` — track download flow (non-DRM).

Use an available source search to find declarations and callers. Codegraph can use the project path C:/Ar/arsound. Package-level Java documentation lists entry points and compatibility details.

Paths:
- EXT = `extensions/arsound/src/main/java/app/revanced/extension/soundcloud/`
- PAT = `patches/src/main/kotlin/app/arsound/patches/soundcloud/`
- Tests = `extensions/arsound/src/test/java/`
