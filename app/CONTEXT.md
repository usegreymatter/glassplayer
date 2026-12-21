# CONTEXT — app

Lifecycle: living

- **Inputs:** Android/TV intents (`ACTION_VIEW`), D-pad/touch/voice input, user prefs, `:shared` library ([`../shared`](../shared)), and Gradle config (`build.gradle.kts`).
- **Job:** Main GlassPlayer Android TV / Android application module (`com.glassplayer.tv`) housing Media3/libmpv playback engines, HUD/sheets, and Compose Hub UI/data/voice layers.
- **Outputs:** Debug/release APKs, AOT baseline profile (`src/main/baseline-prof.txt`), localized EN/AR resources (`src/main/res/`), and JVM/Robolectric unit tests.
- **Human check:** `./gradlew testDebugUnitTest testReleaseUnitTest assembleRelease` (runs in CI via [`../.github/workflows/build.yml`](../.github/workflows/build.yml); no local JDK/Android SDK on this Mac).

## Map
- `build.gradle.kts`, `proguard-rules.pro`: module dependencies, `BuildConfig` fields, R8 minify rules.
- `src/main/java/com/glassplayer/tv/`: `MainActivity.kt`, `Media3Engine.kt`, `MpvEngine.kt`, HUD/sheets, and `hub/` (`browse`, `data`, `focus`, `home`, `policy`, `ui`, `versions`, `voice`).
- `src/main/AndroidManifest.xml`, `src/main/res/`, `src/debug/`: manifests, EN/AR strings, drawables, debug test manifest.
- `src/test/java/com/glassplayer/tv/`: JUnit 4, Robolectric, and Compose D-pad gate tests.

Router: [`../CLAUDE.md`](../CLAUDE.md) · System map: [`../docs/CONTEXT.md`](../docs/CONTEXT.md).
