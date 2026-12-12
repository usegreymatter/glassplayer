# GlassPlayer — ICM Root Map

> **Interpreted Context Methodology (ICM) Entry Point.** Read this file first before touching code. For deep component contracts and non-negotiable invariants, read [docs/CONTEXT.md](docs/CONTEXT.md).

## 1. Project Identity
- **What it is:** 100% local, open-source (MIT), **Clean-Shell** 4K HDR media player for Android TV, Google TV, and Android phones/tablets (`com.glassplayer.tv`, `minSdk 26`, `compileSdk 35`, Kotlin + Jetpack Compose).
- **Zero hardcoded scraper URLs / zero hosted content:** GlassPlayer ships no built-in scrapers, indexes, or media links. Users bring their own Real-Debrid / cloud keys, TMDB key, optional OpenAI/SubDL/OpenSubtitles/Trakt keys, and Stremio-protocol addon URLs via the LAN QR setup page (`:8765`).
- **Dual playback engine:** AndroidX Media3 (`1.5.1`, hardware 4K HDR10/HDR10+ overlay + 23.976 Hz frame-rate matching) with seamless mid-playback handoff (`EngineHandoff`) to `libmpv` (`0.5.1`) for unsupported codecs, DTS-only tracks, or external audio/subtitle edge cases.

## 2. Build, Test & CI Truth
- **No local JDK or Android SDK on this Mac.** Do NOT attempt `./gradlew` locally expecting it to compile; all builds, unit tests, signing, and releases run on GitHub Actions.
- **CI workflow:** `.github/workflows/build.yml` (`ubuntu-latest`, Temurin JDK 17, installs `ffmpeg` for `MkvProbe` tests).
  - Runs `./gradlew testDebugUnitTest testReleaseUnitTest assembleRelease` on every push to `main`, PR, and `v*` tag.
  - Signs release APKs using GitHub Actions encrypted secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) decoded into `$RUNNER_TEMP/glassplayer.keystore`.
  - Pushing a `v*` tag automatically publishes a GitHub Release with `app-release.apk`.
- **Verification commands (from Mac):**
  - `gh run list --limit 3` / `gh run watch <id> --exit-status`
  - `gh run view <id> --log-failed` (on CI failure)
  - `gh release view <tag> --json tagName,url,assets`

## 3. High-Level Directory Map
```text
app/src/main/java/com/glassplayer/tv/
├── GlassPlayerApp.kt              # Application: Coil 3 bounded memory/disk caches
├── MainActivity.kt                # Entry point, ACTION_VIEW external player, engine lifecycle, PiP, frame-rate, family-skip runner
├── PlayerEngine.kt                # Engine interface, PlayerUiState, EngineHandoff, RebufferTracker, SkipSegment, SleepTimerMode
├── Media3Engine.kt                # Primary 4K HDR10/HDR10+ Media3 ExoPlayer engine
├── MpvEngine.kt                   # Fallback libmpv engine (process-wide MPVLib singleton)
├── AudioSyncHelper.kt             # Audio route detection (BT/HDMI/USB/TV) & 2-tap lip-sync math
├── DialogueBoostAudioProcessor.kt # Media3 PCM +6 dB dialogue boost DSP
├── MkvProbe.kt                    # Ranged-HTTP EBML header / MKV chapter & title prober
├── MinimalGlassOverlay.kt         # In-player HUD, scrub preview, sheets, touch gestures, Soft-HDR subtitles
├── PlayerPrefs.kt                 # SharedPreferences wrapper for playback, subtitle, family-skip & UI settings
├── hub/data/                      # Networking, persistence, debrid, scrapers, subtitles, LAN server, updater
├── hub/ui/                        # Compose TV/Mobile Hub screens, Spatial Stage, HubViewModel, HubTheme
└── hub/voice/                     # Local + OpenAI voice commands, VAD capture, 3-tier SceneJumpResolver
app/src/test/java/com/glassplayer/tv/   # Pure-JVM JUnit 4 unit & red-team invariant tests (run in CI)
docs/CONTEXT.md                    # Layered architecture reference & non-negotiable invariants
.github/workflows/build.yml        # Authoritative CI build, test, sign, and release pipeline
```

## 4. Parallel Agent / Swarm File-Ownership Boundaries
When splitting work across parallel workers, assign **non-overlapping file sets** by layer:
- **Playback Core:** `PlayerEngine.kt`, `Media3Engine.kt`, `MpvEngine.kt`, `AudioSyncHelper.kt`, `MkvProbe.kt`
- **Activity & Lifecycle Wiring:** `AndroidManifest.xml`, `MainActivity.kt`, `hub/ui/HubViewModel.kt`
- **Player HUD & Gestures:** `MinimalGlassOverlay.kt`
- **Hub Data & Filtering:** `hub/data/*` (e.g., `FamilySkipEngine.kt`, `SubtitleDownloadClient.kt`, `StreamRanker.kt`, `WatchProgressStore.kt`, `LanConfigServer.kt`, `AppUpdateChecker.kt`) + `PlayerPrefs.kt`
- **Hub UI Screens:** `hub/ui/HubHomeScreen.kt`, `HubSearchScreen.kt`, `HubDetailScreen.kt`, `HubSettingsScreen.kt`, `HubTheme.kt`, `GlassHubNavHost.kt`
- **Voice AI:** `hub/voice/*`, `hub/ui/VoiceOverlay.kt`
- **Verification & Release:** `app/src/test/**`, `app/build.gradle.kts` (version bumps)
- **Docs & Tooling:** `CLAUDE.md`, `docs/**`, `README.md`, `.gitignore`

Never let two agents edit `MainActivity.kt`, `HubViewModel.kt`, `MinimalGlassOverlay.kt`, or `PlayerPrefs.kt` concurrently.

## 5. CodeGraph CLI Usage (Fast Local Symbol Intelligence)
`codegraph` (`/opt/homebrew/bin/codegraph`) natively indexes this Kotlin codebase (`.codegraph/` is gitignored — never commit it).
- `codegraph sync` — refresh index after edits
- `codegraph status` — check index health & node/edge counts
- `codegraph query <symbol>` — locate classes, methods, fields, and tests
- `codegraph callers <symbol>` / `codegraph callees <symbol>` — trace call graphs
- `codegraph impact <symbol>` — blast-radius analysis before refactoring
- `codegraph explore <topic>` — retrieve relevant source + call paths in one shot

## 6. Deep Context
Read [docs/CONTEXT.md](docs/CONTEXT.md) before modifying playback handoffs, security boundaries, subtitle/archive extraction, progress persistence, D-pad/scroll performance, or `MPVLib` lifecycle code.
