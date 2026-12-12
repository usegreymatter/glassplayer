# ICM Domain: Compose UI, Themes & Navigation

Covers `app/src/main/java/com/glassplayer/tv/hub/ui/*` and `app/src/main/java/com/glassplayer/tv/hub/voice/*`.

---

## 1. Screen Map & Navigation (`GlassHubNavHost.kt`, Modular `HubViewModel`)

- **`HubViewModel` Architecture (`package com.glassplayer.tv.hub.ui`):** Split cleanly into 4 cohesive files with 100% backwards-compatible public API (all `viewModel::...` callable references and cross-package calls stay direct member functions on `HubViewModel`):
  - `HubViewModel.kt` — UI state classes, `StateFlow`s, init, navigation, profiles, Home/Catalog/Search/Detail/Library flows, settings setters, and thin member wrappers.
  - `HubViewModelPlayback.kt` — Stream scraping/ranking, debrid resolution, `smartPlay`, `resolveAndLaunch`, Local Cache launch/preload, `switchPlaybackSource`, subtitle auto-fetch/search/translation, next-episode prefetch, and play-focus prewarm.
  - `HubViewModelVoiceAndAi.kt` — Voice session delegate & commands, scene-jump resolution, AI chapters, Taste DNA, spoiler-free recap, explain-ending, and natural-language voice query helpers.
  - `HubViewModelSocialAndOps.kt` — Watch Party, Smart Home Webhook, Trakt/RD OAuth, RD Cloud browser, LAN Config Server / Phone Remote, Quality Radar, App Updater, and Wi-Fi speed test.

| Screen | Role |
|---|---|
| `HubHomeScreen.kt` + `SpatialCinemaStageHome.kt` | Home hub supporting 3 layouts: **Spatial Cinema Stage** (`SpatialCinemaStageHome.kt` — full-screen backdrop, ambient glow, top-right capsule, deck tabs for Continue Watching / My Library / Trending Movies / Trending Shows), **Left Icon Rail**, and **Top Bar** (`HubHomeScreen.kt`). |
| `HubSearchScreen.kt` | Unified search with pinned **All / Movies / TV** segmented control, **Genres** & **Services** (`GENRES` / `SERVICES`) browsing toggle, live result count, and voice search integration. |
| `HubDetailScreen.kt` + `HubDetailSections.kt` | Movie/series detail hero, Smart Play, and top actions (`HubDetailScreen.kt`) paired with modular `internal` lower sections & modals (`HubDetailSections.kt`: Plain-English Quality/Versions cards, Season/Episode selector, Collection, Cast/Crew, Similar titles, More/Recap/Explain-Ending modals). |
| `HubSettingsScreen.kt` + `HubSettingsPlaybackPane.kt` | Categorized settings shell (`HubSettingsScreen.kt`: Services & Addons, Themes & Layout, Backup/Restore, Auto-Updater) paired with `HubSettingsPlaybackPane.kt` (`PlaybackAppPane` — 0ms optimistic `PlayerPrefs` toggles for Auto Subtitles, Family Safe Mode + Skip-List, Panic Skip, 24Hz Frame Rate, TV Safe Margin, and Wi-Fi Speed Test). |
| `HubLibraryScreen.kt` / `PosterGridScreen.kt` / `RdCloudScreen.kt` / `HubProfileScreen.kt` | Watchlist/Library, paginated poster grids, Real-Debrid cloud browser, and household profile/PIN switcher. |
| `VoiceOverlay.kt` + `hub/voice/*` | `LocalVoiceCommandParser` (offline), `VoiceAudioCapture` (16 kHz PCM + VAD + BLE zero-frame watchdog), `OpenAiVoiceClient` (Structured Outputs + zero-spoiler Q&A), `SceneJumpResolver` (3-tier grounded scene jump). |
| `AmbientScreensaverOverlay.kt` | 4K ambient cinema backdrop screensaver. |

---

## 2. Themes & Daylight Paper Contrast (`HubTheme.kt`)

Four built-in `HubThemeMode` palettes plus optional **Auto Day/Night** (7 AM – 6 PM Daylight Paper, dark theme at night):
- **Pure OLED** (`PURE_OLED`) — true `#000000` canvas for OLED TVs.
- **Minimal Glass** — deep dark translucent surfaces with subtle edge-lit sheen.
- **Warm Cinema** — warm theater dark palette.
- **Daylight Paper** (`DAYLIGHT_PAPER`) — glare-free light mode with WCAG 2.1 contrast. All scrims and gradients (e.g., the 5-stop hero scrim in `HubHomeScreen`) MUST anchor to `palette.canvas` rather than hardcoded black so Daylight Paper remains crisp and legible.

---

## 3. Responsive `<600dp` Phone vs. TV/Tablet Rules

Defined in `HubTheme.kt` (`screenWidthDp < 600` -> `isCompactPhone = true`):
- **Home layout:** Automatically forces `HubHomeLayout.TOP_BAR` on `<600dp` windows (disabling Spatial Stage and Left Rail so navigation never crowds compact screens).
- **Grid density:** Adapts poster columns (`3` on `<600dp` phones, `4`–`5` on tablets/TVs/ultrawides).
- **Detail & Settings:** Hero header in `HubDetailScreen` stacks vertically on `<600dp`; `HubSettingsScreen` switches from a 2-column TV sidebar to horizontal category pills + full-width pane below.
- **Player HUD (`MinimalGlassOverlay.kt`):** Uses `screenWidthDp < 600` (`isCompactWidth`) to compact pill spacing and enable touch gestures strictly on non-TV touchscreens.

---

## 4. Non-Negotiable UI & Performance Invariants

1. **0-Byte Scroll Rule:** Moving D-pad focus or scrolling across rails, grids, or Spatial Stage cards in `HubHomeScreen` / `PosterGridScreen` MUST NEVER trigger TMDB or scraper network requests. Hero previews use already-loaded `MediaItemMeta` (`w780` backdrops, `w300` logos) served through bounded Coil 3 caches.
2. **D-Pad Focus Stability:** Use stable `key` and `contentType` lambdas on `LazyRow` / `LazyColumn` / `LazyVerticalGrid` (e.g., `spatial_cw_${it.storageKey}`), preserve focus restoration when returning from Detail/Player, and avoid stealing focus on background state updates.
3. **TV Safe Area:** `GlassHubNavHost.kt` observes `PlayerPrefs.tvSafeAreaDp` (`0 / 16 / 28 dp`) live via `SharedPreferences.OnSharedPreferenceChangeListener` and applies outer canvas-backed padding on non-compact TV hubs without clipping focus rings.
