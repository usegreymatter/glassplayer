# GlassPlayer — Architecture and Ownership

Lifecycle: living

## Repository Layout

```text
app/src/main/baseline-prof.txt         # ART AOT Baseline Profile (HRF) for cold-start, Hub scroll, HUD, engines
app/src/main/java/com/glassplayer/tv/
├── GlassPlayerApp.kt              # Coil 3 bounded caches + background daemon TLS/DNS preconnect (TMDB/RD)
├── MainActivity.kt                # Entry point, external player, PiP (PhonePipPolicy.kt), 24Hz, engine lifecycle
├── PhonePipPolicy.kt              # Unified :app phone/foldable PiP aspect-ratio & pause policy helpers
├── ExternalVideo*.kt              # Kids: another app's video needs an adult PIN before anything is built (gate, strict read-only profile snapshot, PIN/refusal screen)
├── PlayerRuntimeEffects.kt        # Auto-audio/subtitle track selection (full-over-forced guard), ElfHosted placeholder clip auto-skip, Family Skip runner, launch overlay
├── PlayerEngine.kt                # Engine interface, PlayerUiState, EngineHandoff, SkipSegment
├── Media3Engine.kt                # Primary 4K HDR10/HDR10+ ExoPlayer engine (500ms start, 12s/6s RAM-safe back-buffer)
├── MpvEngine.kt                   # Fallback libmpv engine (0.4s cache-pause-wait, 24MiB/16MiB back-buffer, sub-font=Roboto + Noto fallback, MPVLib singleton, recoverVideoSurface watchdog)
├── AudioSyncHelper.kt             # Audio route detection & 2-tap lip-sync calibration
├── DialogueBoostAudioProcessor.kt # Media3 PCM +6 dB dialogue boost
├── MkvProbe.kt                    # Ranged-HTTP EBML MKV chapter/title prober
├── MinimalGlassOverlay.kt         # 5-pill Apple TV+ Player HUD (Pause/Subtitles/Audio/Versions/Settings), scrubbing, touch gestures + haptics, Soft-HDR subs, TV safe area
├── PlayerSheets.kt                # VisionOS frosted player sheets + 1-click Quick Fix + Chapters/Cast inside Settings (Subtitles, Audio Sync, Versions, Chapters, Cast, Settings)
├── PlayerPrefs.kt                 # SharedPreferences for playback, subs, family skip, UI
├── hub/CONTEXT.md                 # 8-subpackage Hub contract (ui, data, versions, voice, focus, home, policy, browse)
├── hub/data/                      # Network clients (Multi-Debrid failover, TMDB, ranker, subs, IntroDb, FamilySkip, 17 Lan* modules, updater)
├── hub/ui/                        # Unified TV + <600dp Phone Compose screens & 18 modular HubViewModel*.kt slices
├── hub/versions/                  # Instant-first stream/version picker cards, codec badges, and cached-debrid grouping
├── hub/voice/                     # Local + OpenAI voice commands, franchise-scene disambiguation, VAD, SceneJumpResolver
├── hub/{focus,home,policy,browse}/ # D-pad focus memory, home shelf models, Kids/Clean-Shell policy, and catalog cursors
app/src/test/java/com/glassplayer/tv/  # Pure-JVM JUnit 4 & Robolectric unit + red-team invariant tests
shared/ (shared/CONTEXT.md)            # Android library: MediaModels, TraktClient, TraktSession, LibrarySync + 6 unit test suites
```

## Parallel Swarm File-Ownership Zones
Assign **disjoint file sets** when running parallel builders. Never edit `MainActivity.kt`, `HubViewModel.kt`, `MinimalGlassOverlay.kt`, or `PlayerPrefs.kt` from two agents at once:

| Zone | Exclusive Files | Deep Dive |
|---|---|---|
| **Playback Core** | `PlayerEngine.kt`, `Media3Engine.kt`, `MpvEngine.kt`, `AudioSyncHelper.kt`, `MkvProbe.kt` | [playback-and-hud.md](playback-and-hud.md) |
| **Activity & Wiring** | `AndroidManifest.xml`, `MainActivity.kt`, `PhonePipPolicy.kt`, `PlayerRuntimeEffects.kt`, `hub/ui/HubViewModel*.kt` (`18` slices) | [playback-and-hud.md](playback-and-hud.md) |
| **Player HUD & Gestures** | `MinimalGlassOverlay.kt`, `PlayerSheets.kt` | [playback-and-hud.md](playback-and-hud.md) |
| **Hub Data & Prefs** | `hub/data/*` (incl. `LanConfigServer.kt` + `LanConfigHtmlPages.kt`), `PlayerPrefs.kt` | [hub-and-data.md](hub-and-data.md) |
| **Hub UI & Theme** | `hub/ui/HubHomeScreen.kt`, `SpatialCinemaStageHome.kt`, `HubSearchScreen.kt`, `HubDetailScreen.kt`, `HubDetailSections.kt`, `HubSettingsScreen.kt`, `HubSettingsPlaybackPane.kt`, `HubTheme.kt`, `GlassHubNavHost.kt` | [ui-and-navigation.md](ui-and-navigation.md) |
| **Voice AI** | `hub/voice/*`, `hub/ui/VoiceOverlay.kt` | [ui-and-navigation.md](ui-and-navigation.md) |
| **Verifier & Release** | `app/src/test/**`, `app/build.gradle.kts` | [security-and-ci.md](security-and-ci.md) |
| **Docs & Tooling** | `CLAUDE.md`, `docs/**`, `README.md`, `.gitignore` | [security-and-ci.md](security-and-ci.md) |