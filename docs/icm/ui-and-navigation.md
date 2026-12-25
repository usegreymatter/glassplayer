# ICM Domain: Compose UI, Themes & Navigation

Lifecycle: living

Covers `app/src/main/java/com/glassplayer/tv/hub/ui/*` and `app/src/main/java/com/glassplayer/tv/hub/voice/*`.

---

## 1. Screen Map & Navigation (`GlassHubNavHost.kt`, Modular `HubViewModel`)

- **`HubViewModel` Architecture (`package com.glassplayer.tv.hub.ui`):** Split cleanly into `18` cohesive `HubViewModel*.kt` files (`HubViewModel.kt` + `Playback`, `VoiceAndAi`, `SocialAndOps`, `Browse`, `DeviceSettings`, `ExternalAudio`, `HeroFacts`, `HomeExtras`, `HomeRows`, `KidsStored`, `Onboarding`, `PhoneLink`, `Search`, `Sources`, `Startup`, `Trakt`, `VoiceListen`) with 100% backwards-compatible public API:
  - `HubViewModel.kt` — UI state classes, `StateFlow`s, init, navigation, profiles, Home/Catalog/Search/Detail/Library flows, settings setters, and thin member wrappers.
  - `HubViewModelPlayback.kt` — Stream scraping/ranking, debrid resolution, `smartPlay`, `resolveAndLaunch`, Local Cache launch/preload, `switchPlaybackSource`, subtitle auto-fetch/search/translation, next-episode prefetch, and play-focus prewarm.
  - `HubViewModelVoiceAndAi.kt` — Voice session delegate & commands, scene-jump resolution, AI chapters, Taste DNA, spoiler-free recap, explain-ending, and natural-language voice query helpers.
  - `HubViewModelSocialAndOps.kt` — Watch Party, Smart Home Webhook, Trakt/RD OAuth, RD Cloud browser, LAN Config Server / Phone Remote, Quality Radar, App Updater, and Wi-Fi speed test.
  - `LanguageReload.kt` — a content-language change keeps the route stack and asks again for (or settles) every load it cancels, under the current route too.

| Screen | Role |
|---|---|
| `HubHomeScreen.kt` + `SpatialCinemaStageHome.kt` | Home hub supporting 3 layouts: **Spatial Cinema Stage** (default on TV — `SpatialCinemaStageHome.kt` with full-screen `w1280` backdrop, ambient glow, top-right capsule, infinite paginated decks for Continue Watching / For You / Vibes / My Library / Trending Movies / Trending Shows / Services, and explicit 3-tier vertical D-pad `focusProperties`: `topNavFocus` ↔ `activeDeckTabFocus` ↔ `firstCardFocus`), **Left Icon Rail**, and **Top Bar** (`HubHomeScreen.kt`). |
| `HubSearchScreen.kt` (+ `SearchHeader` / `SearchFilterRow` / `SearchFiltersSheet` / `SearchResults` / `SearchBackdrop` / `SearchLayout` / `SearchRouteHost`) | TV-first Search over a living `w1280` backdrop with `resolveMovieAmbientGlow`. One header row (Back, field, mic) and one filter row (All / Movies / Shows + `Filters` sheet with Genres / Services / Vibes; a person search leads with photo, name, film/show counts and All / Films / Shows), header ≤22% of screen height. Clipped 6-column grid sized by `searchGridLayout`, focus scroll rests on row boundaries (`searchRowScrollDistance`), recent-search chips when empty. D-pad tiers: `searchFieldFocus` ↔ `modeBarFocus` ↔ `activeChipRowFocus` (recents) or `firstResultFocus`. Fixtures: `ScreenMatrixActivity --es screen search`; checks: `tools/gp-d10-shots.py`. |
| `HubDetailScreen.kt` + `HubDetailSections.kt` | Movie/series detail hero, frosted amber **`In Theaters`** pill (via `TmdbClient.isLikelyInTheatersOnly`, <=35 days movie window), Smart Play, and top actions (`HubDetailScreen.kt`) paired with modular `internal` lower sections & modals (`HubDetailSections.kt`: Instant-first `sortVersionsInstantFirst` Quality/Versions cards with `"Instant"` vs `"Needs Download"` badges, Season/Episode selector, Collection, Cast/Crew, Similar titles, More/Recap/Explain-Ending modals). |
| `HubSettingsScreen.kt` + `HubSettingsPlaybackPane.kt` | VisionOS frosted glass categorized settings shell (`HubSettingsScreen.kt`: 0ms `drawBehind` ambient glow, frosted sidebar capsule with active indicator pills, uniform `24.dp`/`20.dp` specular panes, Services & Addons, Themes & Layout, Backup/Restore, Auto-Updater) paired with `HubSettingsPlaybackPane.kt` (`PlaybackAppPane` — 0ms optimistic `PlayerPrefs` toggles for Auto Subtitles, Family Safe Mode + Skip-List, Panic Skip, 24Hz Frame Rate, TV Safe Margin, and Wi-Fi Speed Test). |
| `HubLibraryScreen.kt` / `PosterGridScreen.kt` / `RdCloudScreen.kt` / `HubProfileScreen.kt` | Unified VisionOS Watchlist/Library & paginated poster grids (living `w1280` `ARGB_8888` `Crossfade` backdrops, `resolveMovieAmbientGlow`, `index ± 1` `prefetchBackdrop`, frosted header/filter docks, 1-line focused preview strip), Real-Debrid cloud browser, and VisionOS frosted household profile/PIN switcher with avatar-tinted 0ms GPU radial glow. |
| `VoiceOverlay.kt` + `hub/voice/*` | `LocalVoiceCommandParser` (offline, `extractSearchQuery` prefix & actor-phrase stripping + `isActorFilmographyQuery`), `VoiceSessionController` (graceful local/TMDB fallback + deterministic `pickBestFranchiseMatch` franchise-scene disambiguation inside `evaluateAmbiguityGate`), `VoiceAudioCapture` (16 kHz PCM + VAD + BLE zero-frame watchdog), `OpenAiVoiceClient` (Structured Outputs with franchise+scene resolution, actor/director filmography routing, and zero-spoiler Q&A), `SceneJumpResolver` (3-tier grounded scene jump with non-fatal 4.5s English `.srt` auto-fetch pre-step in `HubViewModelVoiceAndAi.kt` when chapters are missing). Hardware remote keys (`KEYCODE_STAR`, `KEYCODE_VOICE_ASSIST`, `KEYCODE_ASSIST`, `KEYCODE_SEARCH`, `KEYCODE_BOOKMARK`) and the `.VoiceLauncherActivity` alias (no voice URI) launch voice via `GlassHubNavHost` / `MainActivity` (`shouldHandleVoiceShortcutKey` protects active text fields; free-tier users invoke Android `ACTION_RECOGNIZE_SPEECH` directly without requiring `RECORD_AUDIO`). |
| `AmbientScreensaverOverlay.kt` | 4K ambient cinema backdrop screensaver. |

---

## 2. Themes & Daylight Paper Contrast (`HubTheme.kt`)

Four built-in `HubThemeMode` palettes plus optional **Auto Day/Night** (7 AM – 6 PM Daylight Paper, dark theme at night):
- **Pure OLED** (`PURE_OLED`) — true `#000000` canvas for OLED TVs.
- **Minimal Glass** — deep dark translucent surfaces with subtle edge-lit sheen.
- **Warm Cinema** — warm theater dark palette.
- **Daylight Paper** (`DAYLIGHT_PAPER`) — glare-free light mode with WCAG 2.1 contrast. All scrims and gradients (e.g., the 5-stop hero scrim in `HubHomeScreen`) MUST anchor to `palette.canvas` rather than hardcoded black so Daylight Paper remains crisp and legible.
- **RAM-Aware 4K Sharpness Scaling (`HubTheme.kt`):** `rememberOptimizedImageRequest` and `prefetchBackdrop` check `DisplayCapabilities.currentMemoryBudget(context).isCompact` — decoding `1280×720` `ARGB_8888` backdrops and `500×750` posters on standard/high-RAM devices, while capping compact 1.5–2 GB TV sticks at `960×540` backdrops and `360×540` posters (matching cache keys identically).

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
