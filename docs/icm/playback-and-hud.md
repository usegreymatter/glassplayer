# ICM Domain: Playback Engines & Player HUD

Covers `PlayerEngine.kt`, `Media3Engine.kt`, `MpvEngine.kt`, `AudioSyncHelper.kt`, `DialogueBoostAudioProcessor.kt`, `MkvProbe.kt`, `MainActivity.kt`, `PlayerRuntimeEffects.kt`, `MinimalGlassOverlay.kt`, and `PlayerSheets.kt`.

---

## 1. Dual Playback Engine Architecture

- **`Media3Engine`** (`androidx.media3` `1.5.1`): Default engine for true 4K HDR10 / HDR10+ hardware overlay (`SurfaceView`, BT.2020/PQ dataspace), shared OkHttp HTTP/2 DataSource, `DialogueBoostAudioProcessor` (+6 dB PCM), HDMI passthrough, and seamless frame-rate voting. Uses `computePlaybackBufferConfig(isLowRamDevice)` for fast Frame 1 (`bufferForPlaybackMs = 1_250`, `bufferForPlaybackAfterRebufferMs = 2_500`; forward bytes capped at 160 MiB on 4 GB-class devices) and RAM-safe instant `-10s` rewind (`backBufferMs = 12_000` with `retainBackBufferFromKeyframe = true` on standard/high-RAM devices; `6_000` with `retainBackBufferFromKeyframe = false` on compact low-RAM sticks).
- **`MpvEngine`** (`dev.jdtech.mpv:libmpv:0.5.1`): Automatic mid-playback fallback for unsupported codecs, DTS-only tracks, dual-stream external audio, or decoder errors (`vo=gpu`, `gpu-context=android`, `opengl-es=yes`, `deband=yes`, Cinema Clarity). Configured with `cache-pause-wait=0.4` and RAM-scaled `demuxer-max-back-bytes` (`24MiB` standard / `16MiB` compact). Stores `pendingSurface` if attached pre-init, uses runtime `MPVLib.setPropertyString("vo", ...)` under `mpvLock`, queues pre-load seeks (`pendingSeekSec`) until `MPV_EVENT_FILE_LOADED`, and exposes `recoverVideoSurface()` for silent black-screen recovery.
- **Seamless Engine-Switch Veil & Surface Lifecycle (`MainActivity.kt`):** Switching between Media3 and MPV calls `old.detachSurface()` before `old.release()`, keys the `SurfaceView` `AndroidView` by `key(session.id, engine)` with `onRelease` detachment so `libmpv` never hits a contested MediaCodec surface, runs a 6-second MPV black-screen watchdog (`!isPaused && videoWidth == 0` -> `recoverVideoSurface()`), and displays an `AnimatedVisibility` (`tween(220)`) dark frosted cinema transition veil (`"Optimizing playback…"`) until `videoWidth > 0`.
- **Cold-Start & Pre-Play Latency (`baseline-prof.txt`, `HubHttpClient`, `GlassHubNavHost`):**
  - `app/src/main/baseline-prof.txt` ships valid HRF ART Baseline Profile rules (compiled natively by AGP 8.7.2) covering `GlassPlayerApp`, `MainActivity`, `HubHttpClient`, `HubViewModel`, `GlassHubNavHostKt`, `HubHomeScreenKt`, `SpatialCinemaStageHomeKt`, `MinimalGlassOverlayKt`, `Media3Engine`, and `MpvEngine`.
  - `GlassPlayerApp.onCreate()` launches a daemon background thread calling `HubHttpClient.preconnectCoreHosts()` (silent 2s-timeout `HEAD` probes to `api.themoviedb.org` and `api.real-debrid.com`) with 0 ms main-thread cost.
  - `HubHomeScreen` and `SpatialCinemaStageHome` debounce focused Continue Watching cards (`delay(800L)`) to invoke read-only `warmDetailReadOnly` (0 Real-Debrid writes, auto-cancelled on focus move).
- **`EngineHandoff`** (`PlayerEngine.kt`): Immutable snapshot passed across Media3 ↔ MPV hot-swaps and source switches. Preserves position, pause state, speed, audio/subtitle language codes, `subtitlesOff`, `subDelaySec`, `audioDelaySec`, external audio URL, and added external subtitle specs.
- **`AudioSyncHelper`**: Pure JVM-testable output route classifier (`BLUETOOTH` > `HDMI_AVR` > `USB_AUDIO` > `WIRED_HEADPHONES` > `TV_SPEAKERS`), delay clamping/rounding (`-5000..+5000 ms`, 25 ms step), and 2-tap lip-sync calibration math.
- **`MkvProbe`**: Ranged-HTTP EBML parser extracting MKV chapters, title metadata and the video tracks' `DefaultDuration` (the declared exact frame rate, keyed by TrackNumber = Media3 `Format.id`) in a few ranged requests (64 KiB head, then one targeted read per missing Chapters/Info/Tracks element, each with at most one continuation, plus at most one head continuation: typically 1-4, worst case 14).
- **Frame rate = one source of truth (`FrameRateMeasure.kt`):** `Format.frameRate` or Matroska `DefaultDuration` (declared) first; otherwise `PtsFrameRateMeter` (rendered-frame presentation timestamps, >=240 frames, first 2 s after start/seek discarded). Wall-clock render counts are never used for rate decisions. `FrameRateSnap.TABLE` (23.976/24/25/29.97/30/47.952/48/50/59.94/60) with span-derived tolerance; unknown -> null.
- **HDR chip (`hdrChipOf`, `DvHdrBadge.kt`):** HUD and pause line read `hdrBadge`, a pure function of the same `evidenceOf` verdict as the frame-rate policy (PQ -> HDR10, +HDR10+ -> HDR10+, HLG -> HLG, native DV -> Dolby Vision); MPV tone-mapping shows `HDR→SDR` (`mpvHdrBadge`).

---

## 2. Activity Lifecycle, PiP, 24Hz & Runners (`MainActivity.kt`, `PlayerRuntimeEffects.kt`)

- **External Player Mode:** Registers for `video/*` `ACTION_VIEW` intents; resumes from passed position and returns `position`, `duration`, and `end_by` on exit.
- **Picture-in-Picture (PiP):** `AndroidManifest.xml` declares `android:supportsPictureInPicture="true"` and full `configChanges` (`orientation|screenSize|smallestScreenSize|screenLayout|keyboard|keyboardHidden|navigation|uiMode`) so rotation or PiP transitions never destroy playback.
  - `onUserLeaveHint()` enters 16:9 PiP on non-TV API 26+ devices while actively playing (`!isPaused && !hasEnded && durationSec > 0.0`).
  - `onPause()` skips pausing when entering PiP; `onStop()` pauses if PiP is dismissed.
  - Passes `isInPictureInPicture = isInPipMode` into `MinimalGlassOverlay`, which early-returns to hide all chrome.
- **24Hz Cinema Auto Frame-Rate Matching (API 30+):** When `prefs.autoFrameRateMatch` is enabled and `videoFrameRate`/`fps > 0f`, the active engine (the single owner, never `MainActivity`) calls `applySurfaceFrameRate` with `CINEMA_FRAME_RATE_CHANGE_STRATEGY` (seamless-only, deliberate) and resets on detach/release.
- **Keep-screen-on:** `FLAG_KEEP_SCREEN_ON` is held only while `shouldKeepScreenOn(...)` (advancing playback); menus and pause release it for ambient mode.
- **Auto-Configured Audio & Subtitles (`PlayerRuntimeEffects.kt`):**
  - **Audio:** Reads `prefs.preferredAudioLanguage` (`"orig"` keeps the default audio track). When non-`"orig"`, matches embedded `audioTracks` via `matchAudioTrackForLanguage` (`en`/`eng`, `ar`/`ara`, `es`/`spa`, `fr`/`fre`/`fra`) and selects once per session; manual picks in `MainActivity.kt` persist back via `canonicalPreferredAudioLang`.
  - **Subtitles:** Reads `prefs.preferredSubtitleLanguage` (`"off"` keeps subs disabled on init via `shouldDisableSubtitlesOnInit` and clears auto-selected tracks once on load). `filterTracksByLanguage(..., extraKeepLang = prefs.preferredSubtitleLanguage)` ensures the user's preferred subtitle language is never stripped by Language Filter. Matches embedded `subtitleTracks` by language aliases (`en`/`ar`/`es`/`fr`/`de`/`tr`/`hi`) first; if absent — or if the only embedded match is Forced/Foreign-Parts-only (`shouldAutoDownloadSubtitles`) — and `prefs.autoDownloadSubtitles` is true, calls `hubViewModel.autoFetchPreferredSubtitle(session, prefLang)`. Default subtitle color is crisp Cinema White (`#F5FFFFFF` with `#DD000000` border) and Late-Night Audio uses warm-white (`#EBECE5D8`). Manual track picks persist back to `prefs.preferredSubtitleLanguage`.
- **Debrid Placeholder Clip Auto-Skip (`PlayerRuntimeEffects.kt`, `HubViewModelPlayback.kt`):** `isSuspectedDebridPlaceholderClip` detects 3–59s ElfHosted/debrid "Not ready yet" placeholder clips on both full movies (`>= 40 min`) and TV episodes (`>= 15 min`, ignoring `< 15 min` shorts) and auto-advances through ordered untried candidates (capped at `MAX_PLACEHOLDER_AUTO_SKIPS = 2`).
- **Live Family Skip & Profanity Mute Runner (`PlayerRuntimeEffects.kt`):** Parses external `.srt` profanity ranges via `FamilySkipEngine.parseSrtProfanityRanges(...)` when `prefs.familyMuteProfanity` is on, and loads HTTPS-only, SSRF-validated EDL/JSON from `prefs.familySkipListUrl` (via `LanConfigServer.validateFamilySkipListUrl`) when `prefs.familyAutoSkipExplicit` is on. On playback ticks: `SkipAction.SKIP` seeks to `range.endSec + 0.25`; `SkipAction.MUTE` mutes `STREAM_MUSIC` and restores automatically past `range.endSec` and on dispose.

---

## 3. Player HUD, Sheets & Input (`MinimalGlassOverlay.kt`, `PlayerSheets.kt`)

- **5-Pill Apple TV+ Bottom HUD & Modular VisionOS Frosted Sheets (`MinimalGlassOverlay.kt`, `PlayerSheets.kt`):** Clean 5-pill TV bottom bar (`Pause · Subtitles · Audio · Versions · Settings`, plus `Next Ep` when applicable, `Family Skip` only when Family Mode is enabled, and `Lock` strictly on touchscreens). Top-left HUD badges show only clean cinema metadata (`4K`/`HD`, `Dolby Vision`/`HDR`, `Surround`/`Dolby Atmos`, frame rate, speed, sleep timer — no engine or raw codec jargon). `PlayerSheets.kt` houses `TapToSyncSubtitlesModal` and `PlayerActiveSheetHost` (uniform `24.dp` frosted obsidian glass, vertical-gradient specular borders, `GlassSheetHeader` with plain-English subtitles and touchscreen `X` close button, touchscreen tap-outside scrim, touch-tappable `-0.25s / Reset / +0.25s` subtitle timing card) dispatching to 8 focused sheets. `PlayerSettingsSheetContent` leads with TV D-pad focusable **"Quick Fix"** rows (`SettingsSheetRow.QuickFixEngine` / `QuickFixVersion` / `QuickFixAudioDelay`: *Switch Video Mode*, *Try Another Version*, *Fix Audio Delay*), followed by `Chapters`, `Cast & Info`, and plain-English settings (*Video Mode* `Fast`/`Compatibility`, *Late-Night Audio*).
- **TV Safe Area (`tvSafeAreaDp`):** `MinimalGlassOverlay` applies `Modifier.padding(tvSafeAreaDp.dp)` to the TV HUD chrome while keeping `ComposeSubtitles` full-screen outside the inset so bitmap PGS/VobSub coordinates remain aligned with the video surface.

- **Progressive Hold-to-Scrub (TV D-pad, zero buffering storms):** Quick tap (`repeatCount == 0`) seeks `±10s`. Holding Left/Right accelerates preview steps (`1..4 -> 10s`, `5..10 -> 30s`, `11..18 -> 120s`, `19+ -> 300s`) with floating timestamp, signed delta, and chapter name, committing a **single** `onSeekAbsolute(...)` on `KeyUp` (with a 1.2s safety fallback).
- **1-Tap Chapter Jump:** `KEYCODE_CHANNEL_UP`/`MEDIA_NEXT` and `KEYCODE_CHANNEL_DOWN`/`MEDIA_PREVIOUS` jump chapters with a toast showing the target chapter title.
- **Family Panic Skip (`MEDIA_FAST_FORWARD` long-press, or `Family Skip` pill when Family Mode is enabled):** Mutes `STREAM_MUSIC` (auto-restores after `1.2s` and on dispose), jumps forward `panicSkipSeconds` (default `45s`), and displays a confirmation toast.
- **Phone/Tablet Touch Gestures (gated by `!isTv && FEATURE_TOUCHSCREEN`):**
  - Left-third vertical drag → screen brightness; right-third vertical drag → volume.
  - Horizontal drag → precision timeline scrub (commits on release).
  - Right-half press-and-hold (380ms) → temporary `2.0x` speed with guaranteed snap-back in `try/finally`.
  - 2-finger pinch → toggles `Fit ↔ Fill` aspect mode.
  - **Touch Lock** (`Lock` pill) → locks controls/gestures until `Unlock` pill is tapped.
  - **Tactile Haptics** (`LocalHapticFeedback.current`, strictly gated by `isTouchscreenDevice`) → `LongPress` on `2.0x` hold lock, 2-finger pinch `Fit ↔ Fill`, Touch Lock toggle, and Family Panic Skip; `TextHandleMove` on double-tap `±10s`, Replay 10s, and brightness/volume/scrub engagement.

---

## 4. Non-Negotiable Playback Invariants

1. **Resume-Position Stale-Write & `00:00` Wipe Guards:** Never overwrite saved progress with `00:00` during buffering or before initial load; both `Media3Engine` and `MpvEngine` enforce 1-shot verified resume seek on load.
2. **`MPVLib` Process-Wide Singleton & Teardown Order:** Only one `MpvEngine` may be attached at a time. On `EngineSession` hot-swaps or next-episode transitions, the old `MpvEngine` MUST detach its surface, remove its observer, and call `MPVLib.destroy()` before a new instance initializes.
3. **RTL & Arabic / CJK Subtitle Fonts (`MpvEngine.kt`):** Android `libmpv` has no `fontconfig`. Always pass the curated fonts directory containing `Roboto` plus static and Android 12–15 variable-font (`-VF.ttf`) Noto fallbacks (`NotoNaskhArabic-VF.ttf`, `NotoSansArabic-VF.ttf`, `NotoNaskhArabic-Regular.ttf`, `NotoSansArabic-Regular.ttf`, `NotoSansCJK-Regular.ttc`, Hebrew, Devanagari, Thai, Cyrillic) to `sub-fonts-dir` and `osd-fonts-dir`, paired with `sub-font=Roboto` so Latin subtitles render in crisp Roboto while `libass` falls back cleanly to the bundled Noto static/VF fonts inside `sub-fonts-dir` for non-Latin scripts.
4. **Fast D-Pad Focus Sync (`MinimalGlassOverlay.kt`):** Synchronize mutable selection indices against rapid D-pad presses arriving faster than Compose recomposition so `Down xN + OK` never activates a stale row.
5. **URL Hygiene:** Never log raw authenticated media/subtitle URLs (`MpvEngine.redactedUrlHost` strips paths and query strings).
