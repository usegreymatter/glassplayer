# CONTEXT — Compose Hub (`com.glassplayer.tv.hub`)

Lifecycle: living

- **Inputs:** TMDB, signed addon configs (`docs/source-config.md`), Multi-Debrid APIs, `:shared` Trakt models, `PlayerPrefs`, `SecureKeyStore`, D-pad/touch/voice events, and LAN pairing requests.
- **Job:** Owns all non-engine Hub screens, `18` modular `HubViewModel*.kt` slices, network/storage clients, stream version selection, D-pad/phone focus orchestration, policy gates, and voice AI (`313` `.kt` files across `8` subpackages).
- **Outputs:** Immutable Compose UI states, resolved playback launch intents handed to `MainActivity`, persisted watch progress/prefs, and LAN QR/remote HTTP responses.
- **Human check:** `JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=~/Library/Android/sdk ./gradlew :app:testDebugUnitTest --no-daemon --max-workers=2`.

## Subpackage Catalog (`8` subpackages — do not add nested leaf `CONTEXT.md` files)
| Subpackage | Files | Responsibility & key entry points |
| --- | :---: | --- |
| `ui/` | `161` | Unified TV + `<600dp` Phone Compose screens (`GlassHubNavHost`, `SpatialCinemaStageHome`, `HubDetailScreen`, `HubSearchScreen`, `HubSettingsScreen`, `HubTheme`) + **`18` `HubViewModel*.kt`** slices (`HubViewModel` + `17` domain extensions) |
| `data/` | `101` | `TmdbClient`, `MultiDebridRouter` (`RealDebrid`/`TorBox`/`AllDebrid`/`Premiumize`), `StreamScraperClient`, `StreamRanker`, `SubtitleDownloadClient`, `IntroDbClient`, `FamilySkipEngine`, `WatchProgressStore`, `SecureKeyStore`, `17` `Lan*` modules |
| `versions/` | `23` | Instant-first stream/version picker cards, badge/codec classifiers, cached-debrid grouping, and episode source selection |
| `voice/` | `16` | Local + OpenAI voice command parser, VAD, `SceneJumpResolver`, Auto-SRT prefetch, and franchise-scene disambiguation |
| `focus/` | `4` | D-pad focus memory, restoration sentinels, and cross-rail/drawer focus handoff |
| `home/` | `3` | Home hero/rail deck models, row ordering, and continue-watching shelf assembly |
| `policy/` | `3` | Clean-Shell runtime policy, Kids Mode content filtering, and parental gate checks |
| `browse/` | `2` | Catalog/genre filter state and pagination cursors |

## Parallel-Edit Lock
Never edit `ui/HubViewModel.kt`, `../../MainActivity.kt`, `../../MinimalGlassOverlay.kt`, or `../../PlayerPrefs.kt` concurrently across parallel workers; see [`../../../../../../../docs/icm/architecture-and-ownership.md`](../../../../../../../docs/icm/architecture-and-ownership.md).
