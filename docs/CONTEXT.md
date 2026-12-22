# GlassPlayer — System Map (`docs/CONTEXT.md`)

> Layer 2 of the ICM hierarchy. Start at [CLAUDE.md](../CLAUDE.md), use this map to orient across modules and swarm ownership zones, then drill into `docs/icm/*.md`.

## System Architecture

```mermaid
flowchart LR
    UI["Hub UI (Compose)\nHome / Spatial Stage / Search\nDetail / Settings / VoiceOverlay"]
    VM["HubViewModel\n+ GlassHubNavHost"]
    DATA["Hub Data Clients\nTmdb · MultiDebrid · Scraper\nRanker · Subs · IntroDb\nFamilySkip · Progress · LAN"]
    ACT["MainActivity\nACTION_VIEW · PiP · 24Hz\nAuto-Subs · Family Runner"]
    ENG["Playback Engines\nMedia3Engine <-> MpvEngine\n(EngineHandoff · AudioSync)"]
    HUD["MinimalGlassOverlay\nD-pad Scrub · Touch Gestures\nSoft-HDR Subs · Panic Skip"]

    UI <--> VM
    VM <--> DATA
    VM --> ACT
    ACT --> ENG
    ACT <--> HUD
    ENG --> HUD
    DATA -. "Progress / Prefs / Subs / EDL" .-> ACT
```

## Repository Layout

```text
app/src/main/baseline-prof.txt         # ART AOT Baseline Profile (HRF) for cold-start, Hub scroll, HUD, engines
app/src/main/java/com/glassplayer/tv/
├── GlassPlayerApp.kt              # Coil 3 bounded caches + background daemon TLS/DNS preconnect (TMDB/RD)
├── MainActivity.kt                # Entry point, external player, PiP, 24Hz, engine lifecycle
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
├── hub/data/                      # Network clients (Multi-Debrid failover: Real-Debrid/TorBox/AllDebrid/Premiumize, ElfHosted uncached proxy detection, unreleased filter, Smart Similar, Actor/Director filmography), stores, ranker, SharedFormatters, LAN server, updater
├── hub/ui/                        # Unified VisionOS Compose TV/Mobile screens (Spatial Stage 3-tier D-pad focus + infinite decks, VisionOS Search/Grid/Library/Profile/Settings, Instant-first Versions, RAM-aware HubTheme), modular HubViewModel
└── hub/voice/                     # Local + OpenAI voice commands, franchise-scene disambiguation, actor filmography routing, VAD, SceneJumpResolver + Auto-SRT pre-fetch
app/src/test/java/com/glassplayer/tv/  # Pure-JVM JUnit 4 unit & red-team invariant tests
shared/                                # Android library: TraktClient, TraktSession (token renewal) + models (package hub.data); TV overloads stay in app hub/data/TraktClient.kt, and app hub/data/TraktLogin.kt is the only writer of TV Trakt tokens
```

## Parallel Swarm File-Ownership Zones
Assign **disjoint file sets** when running parallel builders. Never edit `MainActivity.kt`, `HubViewModel.kt`, `MinimalGlassOverlay.kt`, or `PlayerPrefs.kt` from two agents at once:

| Zone | Exclusive Files | Deep Dive |
|---|---|---|
| **Playback Core** | `PlayerEngine.kt`, `Media3Engine.kt`, `MpvEngine.kt`, `AudioSyncHelper.kt`, `MkvProbe.kt` | [playback-and-hud.md](icm/playback-and-hud.md) |
| **Activity & Wiring** | `AndroidManifest.xml`, `MainActivity.kt`, `PlayerRuntimeEffects.kt`, `hub/ui/HubViewModel.kt`, `HubViewModelPlayback.kt`, `HubViewModelVoiceAndAi.kt`, `HubViewModelSocialAndOps.kt`, `HubViewModelTrakt.kt` | [playback-and-hud.md](icm/playback-and-hud.md) |
| **Player HUD & Gestures** | `MinimalGlassOverlay.kt`, `PlayerSheets.kt` | [playback-and-hud.md](icm/playback-and-hud.md) |
| **Hub Data & Prefs** | `hub/data/*` (incl. `LanConfigServer.kt` + `LanConfigHtmlPages.kt`), `PlayerPrefs.kt` | [hub-and-data.md](icm/hub-and-data.md) |
| **Hub UI & Theme** | `hub/ui/HubHomeScreen.kt`, `SpatialCinemaStageHome.kt`, `HubSearchScreen.kt`, `HubDetailScreen.kt`, `HubDetailSections.kt`, `HubSettingsScreen.kt`, `HubSettingsPlaybackPane.kt`, `HubTheme.kt`, `GlassHubNavHost.kt` | [ui-and-navigation.md](icm/ui-and-navigation.md) |
| **Voice AI** | `hub/voice/*`, `hub/ui/VoiceOverlay.kt` | [ui-and-navigation.md](icm/ui-and-navigation.md) |
| **Verifier & Release** | `app/src/test/**`, `app/build.gradle.kts` | [security-and-ci.md](icm/security-and-ci.md) |
| **Docs & Tooling** | `CLAUDE.md`, `docs/**`, `README.md`, `.gitignore` | [security-and-ci.md](icm/security-and-ci.md) |

## Domain Guides (`docs/icm/`)
- **[playback-and-hud.md](icm/playback-and-hud.md)** — Engines, `EngineHandoff`, PiP, 24Hz matching, HUD gestures, Family Skip & Auto-Subs, resume/MPVLib/RTL invariants.
- **[hub-and-data.md](icm/hub-and-data.md)** — Data clients, `FamilySkipEngine` / `PlayerPrefs` APIs, caching, persistence, and threading rules.
- **[ui-and-navigation.md](icm/ui-and-navigation.md)** — Compose TV/Phone screens, Spatial Stage, Search, themes, 0-byte scroll, `<600dp` layout, D-pad focus.
- **[security-and-ci.md](icm/security-and-ci.md)** — Clean-Shell policy, LAN/APK/ZIP security invariants, and GitHub Actions build/sign/release runbook.
