# CONTEXT — app

Lifecycle: living

- **Inputs:** Android/TV intents (`ACTION_VIEW`), D-pad/touch/voice input, user prefs, `:shared` library ([`../shared/CONTEXT.md`](../shared/CONTEXT.md)), and `build.gradle.kts` (`minSdk 26`, `compileSdk 36`, Media3 `1.10.1`).
- **Job:** Unified GlassPlayer Android TV + Phone/Tablet application module (`com.glassplayer.tv`) housing Media3/libmpv engines, PiP (`PhonePipPolicy.kt`), HUD/sheets, and Compose Hub ([`src/main/java/com/glassplayer/tv/hub/CONTEXT.md`](src/main/java/com/glassplayer/tv/hub/CONTEXT.md)).
- **Outputs:** Debug/release APKs, AOT baseline profile (`src/main/baseline-prof.txt`), localized EN/AR resources (`src/main/res/`), and JVM/Robolectric unit tests.
- **Human check:** `JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=~/Library/Android/sdk ./gradlew testDebugUnitTest --no-daemon --max-workers=2` (release signing runs in [`../.github/workflows/build.yml`](../.github/workflows/build.yml)).

## Map
- `build.gradle.kts`, `proguard-rules.pro`: module dependencies, `BuildConfig` fields, R8 minify rules.
- `src/main/java/com/glassplayer/tv/`: `MainActivity.kt`, `Media3Engine.kt`, `MpvEngine.kt`, `PhonePipPolicy.kt`, HUD/sheets, and `hub/` (`8` subpackages — see [`hub/CONTEXT.md`](src/main/java/com/glassplayer/tv/hub/CONTEXT.md)).
- `src/main/AndroidManifest.xml`, `src/main/res/`, `src/debug/`: manifests, EN/AR strings, drawables, debug test manifest.
- `src/test/java/com/glassplayer/tv/`: JUnit 4, Robolectric, and Compose D-pad/touch gate tests.

Router: [`../CLAUDE.md`](../CLAUDE.md) · System map: [`../docs/CONTEXT.md`](../docs/CONTEXT.md).
