# GlassPlayer — Layered Architecture & Invariants (`CONTEXT.md`)

> Detailed ICM technical reference companion to [CLAUDE.md](../CLAUDE.md). Every class path and invariant below maps directly to `app/src/main/java/com/glassplayer/tv/`.

---

## 1. Playback Engines Layer (`com.glassplayer.tv`)

| Component | File | Responsibility |
|---|---|---|
| **Contract & State** | `PlayerEngine.kt` | Defines `PlayerEngine` interface, `PlayerUiState`, `EngineHandoff`, `RebufferTracker`, `SkipSegment`, `findActiveSkipSegment`, `SleepTimerMode`, and track/chapter models. |
| **Media3 Engine** | `Media3Engine.kt` | Primary 4K HDR10 / HDR10+ hardware overlay engine (`SurfaceView`, BT.2020/PQ dataspace), OkHttp DataSource backed by shared HTTP/2 pool, `CHANGE_FRAME_RATE_STRATEGY_ALWAYS` + `Surface.setFrameRate` (API 30+), `DialogueBoostAudioProcessor` (+6 dB PCM boost), HDMI audio passthrough, and 1-shot verified resume seek. |
| **MPV Engine** | `MpvEngine.kt` | Automatic fallback engine via `dev.jdtech.mpv.MPVLib` (`vo=gpu`, `gpu-context=android`, `opengl-es=yes`, `deband=yes`, Cinema Clarity). Handles unsupported codecs, DTS-only audio, dual-stream external audio, and complex ASS/SRT subtitles. |
| **Engine Handoff** | `PlayerEngine.kt` (`EngineHandoff`) + `MainActivity.kt` | Preserves playback position, pause state, playback speed, audio/subtitle language codes, `subtitlesOff`, `subDelaySec`, `audioDelaySec`, external audio URL, and added external subtitle specs across Media3 ↔ MPV hot-swaps and source switches. |
| **Audio Sync** | `AudioSyncHelper.kt` | Pure JVM-testable audio output route classifier (`BLUETOOTH` > `HDMI_AVR` > `USB_AUDIO` > `WIRED_HEADPHONES` > `TV_SPEAKERS`), delay clamping/rounding (`-5000..+5000 ms`, 25 ms step), and 2-tap lip-sync calibration math. |
| **MKV Probing** | `MkvProbe.kt` | Ranged-HTTP EBML header parser that extracts MKV chapters and title metadata in at most 2 ranged requests without downloading the full media file. |
| **Activity Orchestration** | `MainActivity.kt` | Routes `ACTION_VIEW` intents directly to external-player mode and launcher starts to `GlassHubNavHost`. Owns engine lifecycle (`EngineSession`), audio focus, pause/exit progress flushing, Picture-in-Picture (`onUserLeaveHint` / `onPictureInPictureModeChanged`), API 30+ frame-rate matching, auto-subtitle selection, and the live Family Skip / Profanity Mute runner. |

---

## 2. Hub Data Layer (`com.glassplayer.tv.hub.data`)

| Component | Responsibility |
|---|---|
| `HubHttpClient.kt` | Single process-wide OkHttp HTTP/2 + transparent gzip connection pool shared across all Hub clients (`TmdbClient`, `RealDebridClient`, `StreamScraperClient`, `SubtitleDownloadClient`, `AppUpdateChecker`, `WatchPartyClient`, `SmartHomeWebhook`). |
| `SecureKeyStore.kt` | AES-GCM Android Keystore-backed `CredentialStore` for TMDB, primary + backup + per-profile Real-Debrid keys, OpenAI, SubDL, OpenSubtitles, Trakt tokens, and user-configured Stremio addon URLs. |
| `TmdbClient.kt` + `CinemetaFallback.kt` | TMDB v3 metadata, trending/discovery rails, transparent logos (`w300`), compact backdrops (`w780`), cast/X-Ray, and Kids Mode filtering, with Cinemeta fallback when TMDB is unavailable. |
| `RealDebridClient.kt` + `DebridProvider.kt` | Real-Debrid Direct API key + OAuth2 Device Flow, mutex-guarded token refresh, 429 backoff, transparent backup-key failover (401/403/429/5xx), expiry tracking, magnet/unrestrict, and cloud library management. |
| `StreamScraperClient.kt` | Metadata-only Stremio-protocol addon queries (`/stream/movie/{imdbId}.json`, `/stream/series/{imdbId}:{s}:{e}.json`), 5-min LRU cache, single-flight request dedup, and parallel `/manifest.json` health probes. **Zero hardcoded scraper URLs.** |
| `StreamRanker.kt` + `ReleaseFilenameParser.kt` | Display-aware stream ranking (HDR10+ vs. Dolby Vision vs. SDR via `DisplayCapabilities.kt`), CAM/TS filtering, preferred audio language boosting, BDMV/foreign-dub-only exclusion, and audio-upgrade selection. |
| `SubtitleDownloadClient.kt` | SubDL API v1 (`.zip` download + safe `.srt`/`.vtt`/`.ass` extraction) with OpenSubtitles REST API v1 fallback, cached under `cacheDir/hub_subtitles`. |
| `IntroDbClient.kt` | Fetches external intro/recap/credits skip segments (`SkipSegment`) and merges with MKV/AI chapter detection (excluding post-credits/mid-credits scenes from pure credits skips). |
| `FamilySkipEngine.kt` | *(v7.1.0+)* Offline-safe Family Mode & profanity filtering engine: parses EDL (`skip`/`mute`/`warn`) and JSON skip ranges (nudity/sex/gore/profanity), scans `.srt` cues for profanity timestamps (`parseSrtProfanityRanges`), masks subtitle text cleanly (`censorSubtitleText`), and evaluates active playback ranges (`findActiveRange`). |
| `WatchProgressStore.kt` + `ProfileStore.kt` + `TraktClient.kt` + `WatchNextPublisher.kt` | Pure-Kotlin JSON persistence (100% JVM-testable) scoped per household profile (SHA-256 salted PINs, Kids Mode): Continue Watching, Watchlist, Quality Radar, Hidden items, Per-Show Track Prefs, Per-Movie Subtitle Delay, Offline Home Cache (`HomeCacheClient.kt`), Trakt scrobbling, and Google TV Watch Next channel publishing. |
| `LanConfigServer.kt` | Local HTTP server (`:8765`) for zero-typing Phone QR setup (`/`), Play on TV (`/play`), Live Remote (`/remote`), Co-Op Movie Picker (`/pick`), Order Magnet (`/order`), and JSON backup/restore cloning. |
| `AppUpdateChecker.kt` | 12-hour cached GitHub Releases checker (`usegreymatter/glassplayer/releases/latest`), atomic `.apk` downloader with strict host/redirect/size validation, and signing-certificate verification before install. |
| `WatchPartyClient.kt` + `SmartHomeWebhook.kt` | 2-house HTTPS Watch Together sync (`GP-XXXX-XXXX`, 90s read timeout) and non-blocking smart-home lighting webhook (`play`/`pause`/`stop`). |

---

## 3. UI & Voice Layers (`com.glassplayer.tv.hub.ui` & `hub.voice`)

| Component | Responsibility |
|---|---|
| `HubViewModel.kt` + `GlassHubNavHost.kt` | Central Hub state holder and navigation graph; coordinates discovery rails, search, detail loading, stream resolution, Quality Radar, Watch Party, auto-subtitle fetch, and player launch handoffs. |
| `HubHomeScreen.kt` | Supports 3 layouts: **Spatial Cinema Stage** (`SpatialCinemaStageHome` — full-screen cinema backdrop, ambient glow, top-right capsule, deck tabs for Continue Watching / My Library / Trending Movies / Trending Shows), **Left Icon Rail**, and **Top Bar** across 4 themes (`Pure OLED`, `Minimal Glass`, `Warm Cinema`, `Daylight Paper`) and responsive phone/tablet/TV grids. |
| `HubSearchScreen.kt` | Unified search across TMDB movies/shows, providers, and voice queries with D-pad + touch support. |
| `HubDetailScreen.kt` | Full movie/series detail view, transparent logo hero, episode selector, Smart Play / Sources sheet, Quality Radar toggle, Not Interested hide, and X-Ray cast. |
| `HubSettingsScreen.kt` | Categorized TV/mobile settings (Accounts & QR LAN Setup, Addons & Health, Playback & Frame-Rate, Subtitles & Family Mode, Themes & Layout, Backup/Restore, Auto-Updater). |
| `MinimalGlassOverlay.kt` | In-player HUD: accelerated D-pad scrubbing + floating preview card, mobile touch gestures, Voice mic pill, Skip Intro / Up Next pills, Night Mode, Sleep Timer, X-Ray Cast, Switch Source, Online Subtitles, Tap-to-Sync, AI Chapters, AI Translation, and Compose Soft-HDR subtitle rendering. |
| `hub/voice/*` + `VoiceOverlay.kt` | `LocalVoiceCommandParser` (zero-latency offline commands), `VoiceAudioCapture` (16 kHz PCM + VAD + BLE zero-frame watchdog), `OpenAiVoiceClient` (transcription, Structured Outputs intent parsing, zero-spoiler Q&A), `SceneJumpResolver` (3-tier grounded scene jump), and `VoiceSessionController`. |

---

## 4. Non-Negotiable Invariants

### A. Security, SSRF, ZIP-Slip & APK Integrity
1. **LAN Config Server (`LanConfigServer.kt`):**
   - Session-authenticated by default via QR token → `HttpOnly; SameSite=Strict` cookie. Bare `http://<tv-ip>:8765` is read-only; mutations and `/api/*` require valid session auth.
   - Blocks cross-origin CSRF and DNS-rebinding `Host` header attacks (tested in `SecurityAndHardeningStressTest`).
2. **Auto-Updater (`AppUpdateChecker.kt`):**
   - **Host allowlist & redirect pinning:** `downloadClient` disables automatic redirects (`followRedirects(false)`, `followSslRedirects(false)`) and validates every hop (max 5 redirects) against `isTrustedApkUrl` (`https://github.com/usegreymatter/glassplayer/...` or `https://objects.githubusercontent.com/...`; loopback allowed strictly in local unit tests).
   - **Path traversal & size cap:** `normalizeVersion` rejects `/`, `..`, and non-semver strings; downloads cap at `MAX_APK_BYTES = 150 MiB` atomically via temp file.
   - **Signing-cert match:** `verifyApkSignatureMatchesInstalled` checks package name and SHA-256 signing certificate digests match the installed APK before invoking the package installer.
3. **Subtitle Archive Extraction (`SubtitleDownloadClient.kt`):**
   - **ZIP-slip & ZIP-bomb guards:** `extractFirstSubtitleFromZip` never trusts archive entry paths — it writes strictly to the sanitized `resolveSafeCacheFile` target, caps entries at `MAX_ZIP_ENTRIES = 64`, caps total decompressed bytes at `MAX_SUBTITLE_BYTES = 5 MiB`, and rejects HTML error pages (`isHtmlResponse`).
4. **URL & Credential Hygiene:**
   - Never log raw authenticated URLs or API keys (`MpvEngine.redactedUrlHost` strips paths/queries). Never embed hardcoded scraper URLs or debrid keys in addon requests.

### B. Resume-Position & Stale-Write Guards
1. **Monotonic timestamp guard (`WatchProgressStore.upsertProgress`):** Rejects stale out-of-order IO writes where `sanitized.updatedAtMs < existing.updatedAtMs` so a delayed periodic tick never overwrites a newer pause/exit/completion save (verified in `V52RedTeamInvariantTest`).
2. **Buffering `00:00` wipe guard & 1-shot verified resume seek:** Never overwrite saved progress with `00:00` while buffering or before initial media load; both `Media3Engine` and `MpvEngine` verify the 1-shot resume seek completes cleanly on load.

### C. Performance & 0-Byte Scroll Rules
1. **0-byte focus/scroll:** Scrolling rails, grids, or Spatial Stage cards in `HubHomeScreen` / `PosterGridScreen` MUST NOT trigger TMDB/scraper network requests on focus change — hero previews use already-loaded `MediaItemMeta` (`w780` backdrops, `w300` logos) and bounded Coil 3 caches.
2. **Shared HTTP/2 pool & single-flight dedup:** All network clients derive from `HubHttpClient.shared`; `StreamScraperClient` deduplicates concurrent identical requests and caches responses for 5 minutes.
3. **Memory budgets (`DisplayCapabilities.kt`):** Scale Coil, Media3, and MPV demuxer (`mpvDemuxerMiB`) buffers based on device RAM so 2 GB TV sticks never OOM while 4 GB+ boxes get full readahead.

### D. `MPVLib` Singleton & Thread Safety
1. **Process-wide singleton:** `dev.jdtech.mpv.MPVLib` is a process-wide native singleton — **only one `MpvEngine` instance may be created/attached at a time**.
2. **Ordered teardown before hot-swap:** During `EngineSession` swaps or next-episode transitions in `MainActivity.kt`, the previous `MpvEngine` must detach its surface, remove its observer, and call `MPVLib.destroy()` before a new `MpvEngine` initializes.
3. **Fast D-pad focus state (`MinimalGlassOverlay.kt`):** Keep mutable focus/selection indices synchronized against rapid D-pad presses arriving faster than Compose recomposition so `Down xN + OK` never acts on a stale row.

### E. RTL & Arabic / CJK Subtitle Font Support
1. **Explicit `sub-fonts-dir` / `osd-fonts-dir` (`MpvEngine.kt`):** `libmpv` on Android has no `fontconfig`. Always pass the bundled/prepared fonts directory containing Latin + Arabic/CJK glyphs to `sub-fonts-dir` and `osd-fonts-dir`.
2. **Never force Latin-only `sub-font=Roboto`:** Leaving `sub-font` unconstrained allows `libass` to fall back to Arabic/CJK glyphs cleanly without tofu boxes, while Compose Soft-HDR subtitles respect system RTL shaping.
