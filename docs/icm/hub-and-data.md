# ICM Domain: Hub Data Layer & Persistence

Covers `app/src/main/java/com/glassplayer/tv/hub/data/*` and `app/src/main/java/com/glassplayer/tv/PlayerPrefs.kt`.

---

## 1. Shared Networking & Caching Rules

- **`HubHttpClient.kt`:** Single process-wide OkHttp HTTP/2 + transparent gzip connection pool. Every Hub client (`TmdbClient`, `RealDebridClient`, `StreamScraperClient`, `SubtitleDownloadClient`, `AppUpdateChecker`, `WatchPartyClient`, `SmartHomeWebhook`) and `Media3Engine.streamOkHttpClient` MUST derive from `HubHttpClient.newBuilder()` rather than creating standalone connection pools.
- **`SharedFormatters.kt`:** Consolidated pure-Kotlin utilities (`LanguageCodes.normalize` / `LanguageCodes.matches` for ISO-639-1/2 & BCP-47 track/ranker matching, and `TimeFormat.formatPlaybackTimestamp` for `H:MM:SS` / `MM:SS` formatting) shared across `PlayerRuntimeEffects`, `StreamRanker`, `SceneJumpResolver`, and `OpenAiVoiceClient`.
- **`DisplayCapabilities.kt`:** Detects `Dolby Vision` / `HDR10+` / `HDR10` / `HLG` / `SDR` via `Display.HdrCapabilities` and computes RAM-tiered memory budgets (`mpvDemuxerMiB`, Coil/Media3 budgets) to protect 2 GB TV sticks while unlocking 4 GB+ boxes.
- **Pure-JVM Testability:** Data clients and persistence stores accept injectable `OkHttpClient` / `File` / lambdas so every critical invariant runs in CI without Android framework stubs.

---

## 2. Core Data Clients & Public APIs

| Class | Key Responsibilities & Contracts |
|---|---|
| `TmdbClient.kt` + `CinemetaFallback.kt` | TMDB v3 discovery, search, transparent logos (`w300`), backdrops (`w780`/`w1280`), cast/X-Ray, Kids Mode filtering, Cinemeta fallback, **Unreleased Future-Title Filtering** (`isReleasedYet` + `release_date.lte`/`first_air_date.lte` on all discovery feeds & offline home cache while preserving explicit search/collections), **Full Actor & Director Filmography Search** (`PersonFilmographyResult`, `searchPersonFilmography`, `extractPersonQuery`, `isStrongPersonNameMatch` — `/search/person` + `/person/{id}/combined_credits` excluding unreleased & talk-show/self credits), `DiscoveryVibe` curated moods, and the deterministic **Smart Similar** ranking engine (`rankSimilarTitles`: excludes self & opposite `mediaType`, drops low-rated noise, boosts collaborative `/recommendations`, shared normalized genres, director matches, era proximity, and rating while penalizing zero-genre-overlap mismatches). |
| `RealDebridClient.kt` + `DebridProvider.kt` | Direct API key + OAuth2 Device Flow, mutex-guarded token refresh, 429 backoff, transparent backup-key failover (401/403/429/5xx), expiry tracking, magnet/unrestrict, and cloud library management. |
| `StreamScraperClient.kt` | Metadata-only Stremio-protocol addon queries (`/stream/movie/{imdbId}.json`, `/stream/series/{imdbId}:{s}:{e}.json`), 5-min LRU cache, single-flight dedup (`ConcurrentHashMap<String, CompletableDeferred>`), and parallel `/manifest.json` health probes. **Zero hardcoded URLs.** |
| `StreamRanker.kt` + `ReleaseFilenameParser.kt` | Display-aware HDR ranking (Samsung HDR10+ vs. DV vs. SDR), CAM/TS filtering, preferred audio language boost, BDMV & foreign-dub-only exclusion. |
| `SubtitleDownloadClient.kt` | SubDL API v1 (`.zip` -> `.srt`/`.vtt`/`.ass` extraction into `cacheDir/hub_subtitles`) with OpenSubtitles REST API v1 fallback. Entry point for `HubViewModel.autoFetchPreferredSubtitle(session, langCode)`. |
| `IntroDbClient.kt` | Fetches external intro/recap/credits `SkipSegment`s; credits matching explicitly excludes post-credits and mid-credits scenes. |
| `FamilySkipEngine.kt` | Pure-Kotlin offline-safe Family Mode engine: `SkipCategory` (`NUDITY`, `SEX`, `GORE`, `PROFANITY`, `INTRO`, `CUSTOM`), `SkipAction` (`SKIP`, `MUTE`, `WARN`), `FamilySkipRange`, `parseEdl(edlText)`, `parseSkipJson(jsonText)`, `parseSrtProfanityRanges(srtText)`, `censorSubtitleText(text)`, and half-open `[startSec, endSec)` `findActiveRange(positionSec, ranges, enabledCategories)`. |
| `WatchProgressStore.kt` | `@Synchronized` pure-Kotlin JSON persistence scoped per `activeProfileId`: Continue Watching (excludes `<3%` / `<30s` and `>=90%`), Watchlist, Quality Radar, Hidden items, Per-Show Track Prefs, Per-Movie Sub Delay, Offline Home Cache (`HomeCacheClient.kt`). Delegates scrobbling to `TraktClient.kt`. |
| `ProfileStore.kt` + `WatchNextPublisher.kt` | Household profiles with SHA-256 salted 4-digit PINs, Kids Mode, and Google TV Watch Next channel publishing (`glassplayer://detail/<type>/<tmdbId>`). |
| `SecureKeyStore.kt` | AES-GCM Android Keystore-backed `CredentialStore` for all API keys, backup/per-profile RD keys, Trakt tokens, and user-configured addon URLs. |
| `LanConfigServer.kt` + `LanConfigHtmlPages.kt` | Local `:8765` HTTP server (`LanConfigServer.kt`: routing, QR session cookies, CSRF, DNS-rebinding, Slowloris, SSRF guards) paired with pure-Kotlin companion HTML/CSS/JS rendering (`LanConfigHtmlPages.kt`) powering QR Setup (`/`), Play on TV (`/play`), Live Remote (`/remote`), Co-Op Picker (`/pick`), Order Magnet (`/order`), and JSON backup/restore cloning. |
| `AppUpdateChecker.kt` | 12-hour cached GitHub Releases checker (`usegreymatter/glassplayer/releases/latest`), atomic APK downloader, and installed-signature verification. |

---

## 3. `PlayerPrefs.kt` (v7.1.0 Keys & Defaults)

SharedPreferences wrapper for playback, subtitle, family-skip, and display settings:
- `preferredSubtitleLanguage: String` (default `"en"`; `SUBTITLE_LANGUAGE_CODES`: `off, en, ar, es, fr, de, tr, hi`)
- `autoDownloadSubtitles: Boolean` (default `true`)
- `preferredAudioLanguage: String` (default `"orig"`; `AUDIO_LANGUAGE_CODES`: `orig, en, ar, es, fr`)
- `panicSkipSeconds: Int` (default `45`, coerced `15..120`)
- `familyMuteProfanity: Boolean` (default `false`)
- `familyAutoSkipExplicit: Boolean` (default `false`)
- `familySkipListUrl: String` (default `""`)
- `autoFrameRateMatch: Boolean` (default `true`)
- `tvSafeAreaDp: Int` (default `0`; `TV_SAFE_AREA_OPTIONS`: `0, 16, 28`)

---

## 4. Thread-Safety & Persistence Invariants

1. **Monotonic Stale-Write Guard (`WatchProgressStore.upsertProgress`):** Rejects writes where `sanitized.updatedAtMs < existing.updatedAtMs` so a delayed 15s tick never overwrites a newer exit/completion save.
2. **Profile Isolation:** `WatchProgressStore.setActiveProfileId` clears all in-memory maps and lazy-loaded flags synchronously before switching to `profiles/<sanitizedId>/`.
3. **Bounded Cache & Single-Flight:** `StreamScraperClient` bounds LRU entries and coalesces concurrent identical lookups so re-entering Detail or switching episodes sends 0 duplicate wire bytes.
