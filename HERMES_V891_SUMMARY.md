# GlassPlayer v8.9.1 — Round A summary

Version 8.9.1 (versionCode 95). Local commits on `hermes/v8.9.1`, base 9f0776d. Not pushed, not device-tested.

## What changed (one commit per item)

1. **STT model.** `OpenAiVoiceClient.DEFAULT_TRANSCRIBE_MODEL` is now `gpt-transcribe` (`gpt-4o-mini-transcribe` shuts down 2027-02-26). No user-facing model setting exists; the only override is the `model` parameter of `transcribeAudio`. `migrateTranscribeModel()` maps the legacy id to the default at the point of use, so any caller or stored value passing the old name is upgraded. Request shape unchanged. Comments in `GlassHubNavHost.kt` / `HubViewModel.kt` updated. Test: `TranscribeModelMigrationTest`.
2. **"Hold OK" hint.** One copy string (`HUB_LONG_PRESS_HINT`) and one component (`HubLongPressHint`) in `HubTheme.kt`. Spatial Home now draws it in the bottom safe-area gutter instead of in the tab row. Non-Spatial Home shows it once (the footer); the Continue Watching / Trending Movies header copies were removed. Library reuses the same string.
3. **Hero title.** Both Home heroes (Spatial, and the pinned hero in `HubHomeScreen`) use the start-aligned text title, not the TMDB logo. The "YOU CAN SEE" indent is baked into the logo artwork (the poster shows it too), so it cannot be fixed in layout code. Detail and screensaver still use logos.
4. **HUD quality labels.** 720P / 30p / HDR etc. are now plain muted text (`HudQualityLabel`), no fill, no border. `GlassBadge` stays for the "AI" / "X-RAY" tags in sheets.
5. **Debug stats overlay — case: already off by default in release; no code change.** The in-app stats pill is opt-in (`PlayerPrefs.showStats` default `false`, toggled via Settings → "Stream Stats HUD"), drawn top-right, with no debug-build branching. The top-left `00:00:07.133 / 214` in the screenshots is burned into the synthetic test clip (`h264 120`): 7.367 s × 30 fps = 221 matches the frame counter. It is not app UI.
6. **Engine / Player Settings sheet.** On TV the sheet now sits above the bottom HUD (top 24dp, bottom 96dp padding), so Audio/Settings stay visible. `GlassSheetList` gets bottom content padding and a bottom fade while more rows exist (the list already scrolled with focus). The outer Quick Fix card is removed; the Quick Fix header and each of its three rows are separate lazy items, so D-pad focus on rows 2-3 scrolls them into view on short (640x360dp) viewports.
7. **Memory budget.** `DisplayCapabilities.currentMemoryBudget(context)` is computed once per process (double-checked, `@Volatile` + `synchronized`). Signature unchanged, so `V710GoatTierTest`'s source assertion still holds. Only a successful probe is cached; the 3072 MB fallback (probe throws / no ActivityManager) is returned uncached and retried on the next call. Test: `MemoryBudgetCacheTest`.
8. **Version + this file.**

## Master Chief: screenshot-verify on device (1920x1080)

- Home: no text collides with the tab row or the "Animation" chip; "Hold OK for options" appears centered at the very bottom until first long-press; hero title is one left edge, matching the tab row.
- Home pinned hero (non-Spatial layout, if reachable): text title, no logo.
- Player t1: top-left shows the title and plain grey text labels (no filled pills, no red tint). Top-left timecode only on the test clip. With Stream Stats HUD off, no stats pill top-right.
- Player Settings sheet: opens fully above the Audio/Settings buttons; bottom fade visible; D-pad down reaches Sleep Timer (last row) fully; no card around the Quick Fix rows.
- Voice mic: transcription still returns text with `gpt-transcribe` (needs a real key; not exercisable offline).
- Phone `<600dp`: Settings sheet placement unchanged (centered).

## Backlog (out of scope)

- Sheet secondary text is 11sp (audit item 11; needs 24sp-at-TV-scale pass).
- "Finish TV Setup" gold pill on Home hero (audit item 8).
- Dim HUD behind the sheet (audit P4 option).
- Poster focus scale/outline, full focused-title under posters, toolbar icon labels, press-count fixes, Arabic/RTL (audit items 9, 10, 7, 13).
- Other callers of `currentMemoryBudget` still run on first call on the main thread (once); `getMemoryInfo` could be warmed in `GlassPlayerApp.onCreate` (already calls it).
- Logo artwork is dropped from Home heroes; a stacked-logo detector could bring logos back for single-line artwork.

## Round P1 (v8.9.2, versionCode 96)

Not pushed, not compiled or unit-tested locally (see "Verification status").

### What changed
1. **Trakt resume corruption.** Trakt progress is percent-only. Pulled entries keep the marker duration `100_000` (`TRAKT_PERCENT_ONLY_DURATION_MS`) and `updatedAtMs` is now Trakt's own `paused_at` (0 when absent), never `now`. Merge (`shouldAcceptTraktEntry`, both Home sync and manual sync) takes Trakt only when it is strictly newer than the local entry. Playback resume uses `planResume`: percent-only entries start at 0 and carry `HubPlaybackSession.resumeFraction`; `PlayerScreen` converts it to ms with the engine's real duration once it is known (>10 s). Heuristic for data written by v8.9.1: an entry with `durationMs == 100_000` is treated as a percentage, so it self-heals on the next real save (a real file of exactly 100.000 s is the only false positive).
2. **Scrobble lifecycle.** `recordPlaybackProgress` no longer scrobbles. `scrobbleLifecycle` (driven by player state in `PlayerScreen`) sends `start` on play/resume, `pause` on a real pause, `stop` on end/exit, using the pure `decideScrobbleAction`. The 15 s tick saves only while playing (`shouldSaveOnProgressTick`) and republishes Watch Next only on a real position change (`shouldPublishWatchNext`).
3. **Manual Next.** Next marks the current episode complete only when ended or >= 90 % (`nextPressMarksComplete`). Otherwise the real position is saved, so a failed next-episode resolve leaves progress unchanged.
4. **Ended state.** Media3: replay after end seeks to 0 and sets `playWhenReady = true`; `hasEnded` clears on seek and on `STATE_READY`. MPV: `hasEnded` clears on a successful seek and when `eof-reached` goes false.
5. Version 8.9.2 / 96.

### Verification status
Local `./gradlew` and `git add/commit` were blocked by the session's permission policy, so nothing here was compiled, tested or committed by the builder. New tests: `TraktProgressTest`, `PlaybackLifecyclePolicyTest`. Run `testDebugUnitTest` first.

### Master Chief must verify on emulator
- Trakt connected, 50 % of a 2 h movie on Trakt only: Play resumes near 1:00:00, not 0:50.
- Existing install with a v8.9.1 Trakt-synced entry: Continue Watching percent unchanged, resume lands at that percent of the real duration.
- Trakt dashboard: one `start` on play, `pause` on pause, `start` on resume, `stop` on exit/end; no `pause` spam every 15 s while playing, no calls while paused.
- Press Next at ~30 % of an episode: the episode is not marked watched and stays in Continue Watching. Press Next when next-episode resolve fails: progress unchanged.
- Let a video end, press OK/Play: Media3 replays from 0 and keeps playing; same via seek in MPV (MPV replay after EOF depends on libmpv keep-open behaviour, check it). Up Next card does not re-trigger.
- Engine hot-swap (Media3 to MPV) mid-playback does not spam Trakt start/pause.

## Round P1b (v8.9.2 / 96, no version bump)

### Changes
- **R1** `EngineExitProbe` (PlaybackPolicy.kt): the exit scrobble reads the newest engine of the request (or its pre-release snapshot) instead of the engine captured when the effect was installed, so a Media3-to-MPV handoff no longer yields a released engine's position.
- **R2** `scrobbleLifecycle` returns Boolean (true = handled/nothing to do, false = only missing/placeholder measurements). PLAYING retries up to 120 x 1 s via `retryScrobbleUntilHandled`; PAUSED/ENDED once. Start is never sent at placeholder 0 position.
- **4d** A live placeholder duration (`liveDurationIsPlaceholder`) returns false before the saved-entry fallback.
- **4a** `SerialTaskQueue` rethrows CancellationException only if the consumer is no longer active.
- **R3** `recordPlaybackProgress(capturedAtMs)`; staged Next commits with `stagedAtMs`, so `upsertProgress` stale-write protection applies.
- **4b** `stagedNextProgress` cleared on Next resolve failure and in `cancelPlayerBackgroundJobs()` (not on generic cancellation).
- **4c** `WatchProgressEntry.percentOnly: Boolean?` (null = legacy). `isPercentOnly = percentOnly ?: (durationMs == 100_000)`. Trakt pulls set true; new real entries set false; persisted only when non-null.

### Tests
New: `P1bFixRoundTest` (4 tests), `hub/data/P1bPercentOnlyTest` (5 tests). Not run: gradle and git commit were blocked in the builder session.

### Master Chief must verify on emulator
- Handoff Media3 to MPV mid-movie, then exit: Trakt `stop` at the late position.
- Fresh movie: scrobble `start` appears once, after duration becomes valid.
- Next at ~95 % then quick back/exit does not overwrite newer progress.
- Trakt-pulled percent resume still seeks to that percent.
- A real file with exactly 100.000 s duration is not treated as percent-only.

## Round P2 (v8.9.3, versionCode 97)

### Changes
1. **RD cache keys.** `RealDebridClient` separates cache key namespaces: `idx:` (file index) and `id:` (file id), so the two can no longer collide.
2. **`EpisodeFileMatcher`.** TV requests require an `SxxEyy` match across RD, TorBox, AllDebrid and Premiumize. There is no largest-file or first-link fallback. A candidate with no matching file fails, so the next source is tried. Movies are unchanged. Known limit: absolute-numbered anime (no `SxxEyy`) goes unmatched.
3. **Subtitle Off persists (`SubtitlePrefs.kt`).** The `off` choice is stored and survives relaunch.
4. **Auto-download toggle and warm cache.** The toggle is respected through a single read path, `subtitleFetchLangOrNull()`. The warm cache key now includes language and episode. Known gap: choosing Off inside the player only sets `PlayerPrefs`, not the hub store.
5. **ZIP extraction.** Subtitle ZIPs are extracted episode-aware and keep the `ass`/`ssa`/`vtt`/`srt` extension.
6. **Per-show track prefs.** Keyed by `mediaType + tmdbId`, with a fallback to the legacy key. A show's subtitle language beats the global one.

### Tests
New: `P2RdCacheKeyTest`, `EpisodeFileMatcherTest`, `SubtitlePrefsTest`, `SubtitleZipAndTrackPrefTest`. testDebugUnitTest + testReleaseUnitTest + assembleRelease green locally.

### Master Chief should verify on emulator
- Play S1E2 from a season-pack source: the correct episode plays, or the next source is tried.
- An episode with no matching file skips to the next source.
- Set subtitles Off, relaunch, and let next-episode prefetch run: no subs appear.
- Switch EN to AR: Arabic is loaded.
- A multi-episode subtitle ZIP gives the right episode's subtitle.
- Movie 123 and show 123 prefs stay independent.
- Existing saved per-show prefs still restore.
