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

## Round P2b (review-2 fixes R2-1..R2-6 + minors)

Not compiled or run in the builder session: Bash was limited to simple commands and gradle was denied. Run the tests below before trusting this.

### What changed
- **Matcher corpus first.** `EpisodeFileMatcherCorpusTest` is a table-driven test with 69 rows. Failing rows are named in the assertion message.
- **R2-1.** A range-looking folder marker (`S01E01-E24`), even one wider than `MAX_RANGE_SPAN`, is now a pack. It is never read as a single episode, and files inside use their own number (`01.mkv`, `E03.mkv`).
- **R2-2.** An explicit season in the basename (`Show.Season.1.E03`) is parsed and beats the folder season. A conflicting season is rejected, and the single-file fallback no longer accepts it. Flattened `E01.mkv`/`E02.mkv` files in a "Show S01" folder match.
- **R2-3.** `4x03` and `2024.1x02` are kept. The year-prefix lookbehind bug is fixed. A single-digit decimal prefix (`DDP5.1x265`) and the codec numbers 264/265 are excluded. The aspect rule is documented on `findNxM`: only the unpadded forms `16x9`, `4x3` and `21x9` are skipped. Resolutions never match.
- **R2-4.** `PremiumizeClient.filenameFromUrl` strips the query and fragment, then percent-decodes as UTF-8. `+` stays literal and malformed escapes fall back to the raw name.
- **R2-5.** `normalizeSubtitlePref` now delegates to `LanguageCodes.normalize`, so `ara` becomes `ar` and `en-US` becomes `en`. The existing assertion that `"eng"` is rejected is replaced, because `eng` now maps to `en`.
- **R2-6.** The debrid cloud fallback no longer takes `links.firstOrNull()` for an episode request. New pure helpers in `ReleaseFilenameParser.kt`: `findReadyCloudTorrentCandidates` and `selectCloudLinkForRequest`. They map files to links by `linkIndex`, or by selected-file order when the counts agree. `tryResolveFromDebridCloudFallback` fetches the details of each candidate, verifies the episode, and skips packs it cannot verify.
- **LAN page.** The subtitle select offers "Off". A stored value that isn't in the list stays selectable, so saving other settings no longer rewrites it.
- **TorBox.** A freshly created torrent is deleted only when files were listed and none matched. If the file list is empty or the fetch failed, the torrent is kept and the candidate is skipped.

### Tests
- New: `EpisodeFileMatcherCorpusTest` and `RoundP2bTest`, which covers URL decoding, cloud link selection, the TorBox delete rule and the LAN options.
- Extended: `SubtitlePrefsTest`.

### Master Chief should verify
- `./gradlew testDebugUnitTest` is green, especially the corpus test. A failing row names itself.
- Premiumize location-only response with a `%20`-encoded filename for the wrong episode: the stream is skipped.
- Cloud fallback for S1E2 from a pack plays E02, not the first file. A pack that can't be verified is skipped.
- The phone config page shows "Off", and saving unrelated settings keeps Off.
- TorBox with the file list temporarily unavailable: the torrent stays in the account.
- Per-show subtitle language stored as `ara` or `en-US` resolves correctly.

## Round S (v8.9.4, versionCode 98)

Security/privacy round. Not pushed. Items 4-6 were written in a session that could not run git or gradle, so they are uncompiled and untested until the CTO runs gradle.

### What changed
1. **S1, no URLs in Logcat.** `switchEngine()` no longer logs the full `EngineHandoff`. It logs only fields redacted through `FlightRecorder`'s existing redaction.
2. **S2, profile PIN.** Changing or removing a PIN, and deleting a PIN-protected profile, need the current PIN (constant-time compare, decision in `ProfilePinPolicy`). Deep links respect the launch profile picker. Kids profiles are unchanged.
3. **S3, LAN key export.** `/api/export-setup?includeKeys=1` returns keys only after a one-time on-TV confirmation (SecureRandom token, TTL of 2 minutes or less, single use). Without it the export succeeds with no keys. Setup sessions now expire.
4. **S4, Watch Next per profile.** Provider IDs are `profile:<profileId>:<type>:<tmdbId>` (`WatchNextPlan.providerId`). `syncAllContinueWatching(context, profileId, entries)` is now a full reconcile. It deletes every row the active profile doesn't want (other profiles, legacy `movie:101` ids, stale rows) and publishes the active profile's top 8, even when its history is empty. It runs from `refreshContinueWatchingAndCreds`, so profile switch and delete reconcile. `publishWatchNext` and `removeWatchNext` now take the profile id. Pure logic is in `WatchNextPlan.kt`.
5. **S5, voice alias guard.** The exported `.VoiceLauncherActivity` alias goes through `VoiceAliasGuard.decide`. It is dropped while the profile picker is showing (route `Profiles` or `showProfilePickerOnLaunch`) and when it repeats within 600 ms. It is deferred when the activity isn't resumed, then honoured in `onResume` only if it is under 3 s old. Cold start goes through the new `voiceAliasLaunchAllowed` gate in `GlassHubNavHost` (visible and picker not showing). The `onNewIntent` ACTION_MAIN Star path is untouched.
6. **Version.** 8.9.4 / 98.

### Tests
- New: `WatchNextPlanTest` (id derivation, select/cap, reconcile diff, empty history), `VoiceAliasGuardTest` (foreground, deferred, picker, debounce, TTL).
- Existing `MinimalistThemeAndLayoutTest` still asserts the legacy two-argument `buildInternalProviderId`, which is kept.
- Items 1-3 carry their own tests in their commits.

### Master Chief should verify on the emulator
- Two profiles A and B. Play a title in A to get Continue Watching, then switch to B. A's row disappears from the Google TV Watch Next row. B with empty history shows none. Switching back to A restores A's row.
- Delete the active profile. The previous profile's rows are gone.
- Legacy rows from 8.9.3 (`movie:101`) are removed on the first Home refresh.
- Launch the Voice alias with the profile picker showing: the mic does not open. Launch it from Home in the foreground: the mic opens once. Fire it twice quickly: one capture.
- The Star button (ACTION_MAIN while in the foreground) still opens the Voice Mic on Home.
- Logcat during an engine switch shows no `http`/`https` URL or query string.
- Changing, removing or deleting a PIN-protected profile asks for the current PIN. The wrong PIN is refused.
- `includeKeys=1` without the TV confirmation exports without keys. Pasting keys from the phone to the TV still works.

## Round S-b (closes Round S MAJORs; no version bump)

Not pushed. Gradle (debug + release unit tests, assembleRelease) run by the CTO.

### What changed
1. **M13, key-less backup no longer wipes a configured TV.** Without TV approval the export omits secret-bearing fields (credential-bearing scraper URLs, smart-light webhook, home-cache and relay URLs). Import leaves any absent field untouched; a key-less backup from an older build (`""` / `[]`) also leaves stored values alone.
2. **M6, one disclosure policy.** `LanConfigServer.disclosableUrl` / `disclosableUrlOrNull` and `evaluateKeyApproval` now cover export, `/api/sync` and the Family Skip URL prefill on the phone setup page (shown as the redacted placeholder; an untouched placeholder keeps the stored URL on `/save`).
3. **M1 + m15, launch picker.** "Continue as <PIN profile>" opens the PIN modal. Back cannot open Home under a locked PIN profile. A single PIN-protected profile now shows the picker at launch. Kids and non-PIN profiles are unchanged.
4. **M4, stale writes.** `WatchProgressStore.upsertProgress`, `removeTitleProgress` and `markTitleWatched` take `expectedProfileId` and drop the write inside the synchronized body when the active profile changed.
5. **m9, PIN attempt budget.** `PinAttemptLimiter`: 5 wrong PINs lock the profile for 30 s, doubling per further lockout up to 15 min, monotonic clock, per profile. Applies to the picker, profile switch, and PIN change/remove/delete.

### Tests
`BackupRoundTripPreserveTest`, `PinAttemptLimiterTest`, `WatchProgressStoreProfileGuardTest`, `ProfilePinPolicyTest` additions. Two existing assertions that encoded the old leak were tightened (`export_withoutApproval_omitsCredentialBearingUrls_butKeepsPlainOnes`, `lanServer_blocksUnauthorizedApiSyncAndDnsRebindingHostHeader`).

### Master Chief should verify on the emulator
- Key-less backup (default download) restored on a TV with an addon and a smart-light webhook: both are still set afterwards.
- `/api/sync` and the phone setup page without TV approval show no token or signed Family Skip query; saving the setup form unchanged keeps the Family Skip URL.
- Launch with a PIN profile as active: picker shows, "Continue as" asks for the PIN, Back does not open Home. Also with a single PIN profile.
- 5 wrong PINs lock for 30 s with a message; a correct PIN during the lock is refused.
- Switch profile during playback: the old profile's progress does not appear in the new profile's Continue Watching.

## Round S-c (no version bump)

Not pushed. Gradle run by the CTO.

### What changed
1. **M6b, userinfo leak in the URL placeholder.** `LanConfigServer.redactedPlaceholder` now parses the URL with `java.net.URI`: http/https only, userinfo (everything before the last `@`) discarded, host must be a strict hostname or IP literal with an optional numeric port. Output is `scheme://host[:port]/[redacted]`; anything unparsable (quotes, spaces, control chars, no scheme, other schemes) becomes `[redacted]`. The old regex that could print `https://SECRET:p/[redacted]` is gone. `/save` placeholder mapping is unchanged.
2. **M1b, PIN bypass closed at one choke point.** `HubViewModel.navigateTo` refuses every route except `Profiles` while the active profile has a PIN that was not verified this launch (`ProfilePinPolicy.isRouteAllowed`, exhaustive over `HubRoute`) and re-raises the picker. This covers voice "go home", LAN `/play`, deep links, auto-play and UI callers. `navigateBack` also refuses to reveal a non-picker route while locked.
3. **Lockout survives relaunch.** `PinAttemptLimiter` persists failure count, lockout count and lock timestamps (no PIN, no hash) via `FilePinLockoutStore` (`files/pin_lockout.v1`, atomic write). Restore is fail closed: while the monotonic clock proves continuity, elapsed = min(monotonic, wall), never negative. After a reboot (monotonic clock lower than the saved one) continuity cannot be proven, so the FULL lock duration is restored; wall time alone is never trusted to shorten a lock. A rewound or advanced wall clock cannot shorten a lock. (S-c originally ignored a corrupt file, which was fail-open; Round S-d fixes that, see below.)
4. **Watchlist, radar and hidden writers are profile-guarded.** `addToWatchlist`, `removeFromWatchlist`, `addRadarItem`, `removeRadarItem`, `hideItem`, `unhideItem` take `expectedProfileId` and return false without writing on a mismatch. Callers capture the id before going to IO; a rejected toggle does not publish a stale list; the Trakt watchlist merge stops when the profile changed.

### Tests
`LanConfigUrlDisclosureTest` (new, hostile URL table), `ProfilePinPolicyTest` (every route), `PinAttemptLimiterTest` (persistence), `WatchProgressStoreProfileGuardTest` (six writers). `BackupRoundTripPreserveTest.apostropheUrls_...`: the input with a space, quote and angle brackets now expects the fixed `[redacted]` (it is not a valid URI) instead of `https://example.test/[redacted]`; the apostrophe cases are unchanged.

### Master Chief should verify on the emulator
- With a PIN profile active and locked at the launch picker, the voice command "go home" is refused: the picker stays and Home does not open.
- Enter 5 wrong PINs, force-stop the app and relaunch: the profile is still locked with a countdown, and the 5-attempt budget did not reset.
- Companion setup page with an addon URL like `https://user:pw@host/addon` (no TV approval) shows `https://host/[redacted]` only, and saving the form unchanged keeps the stored URL.
(Superseded by Round S-d: the page now shows `https://host` rows with IDs, see below.)

## Round S-d (no version bump)

Not pushed. Gradle run by the CTO.

### Root cause
The companion page sent redacted values to the browser and `/save` accepted them back as values (placeholder round-trip). Redaction plus round-trip can never be both leak-free and loss-free: two different URLs can share a placeholder (`https://a.example/path@one` / `https://b.example/path@two`), and a stale form could overwrite newer settings. S-d replaces the mechanism instead of patching it.

### What changed
1. **Write-only credential URLs.** The setup page lists every stored addon as a row: opaque ID + safe label (`scheme://host[:port]`, or `hidden` if it does not parse). Per entry: keep (`scraper_keep=<id>`), delete (omit the ID), replace (`scraper_replace_<id>=<url>`, position kept), add (`scraper_urls`, appended). Home cache, smart-lights webhook, watch-party relay and the family skip-list URL are single entries: blank = keep, a value = replace, `<field>_clear=1` = delete. The stored value is never sent to the page and `/save` never parses a placeholder as a value. Unknown ID, duplicate ID, replace-of-deleted entry, conflicting clear+value, or any submitted value containing `[redacted]` rejects the whole save (400) and nothing is written (validate everything first, then write, under one lock). IDs are the decimal index into the stored list, valid only together with the revision (below), documented in `LanConfigServer`.
2. **Stale-form protection.** `CredentialStore.getConfigRevision()/bumpConfigRevision()` (persisted in `SecureKeyStore`, bumped by every URL setter and by every successful `/save`). The form carries it in a hidden field; a missing, malformed or different revision gets 409 "reload the page" and writes nothing. Fixes the stale-relay overwrite.
3. **Dead code removed.** `redactedPlaceholders`, `isRedactedPlaceholderOf`, `disclosableUrl`, `urlDisplayValue` and the restore branches in `/save` are gone; `redactedPlaceholder` became the display-only `safeUrlLabel`. The JSON disclosure path (`disclosableUrlOrNull`, TV-approval for `/api/sync`, `/api/export-setup`) is unchanged.
4. **PIN lockout store fails closed.** A corrupt (missing `v1` header, malformed or negative record), unreadable or unwritable lockout store now locks every profile for the base window (30 s) from load; a store that never existed is a fresh install. Fixed the Round S-c reboot wording above.

### Behaviour changes to know about
- `/save` without a valid `revision` is refused, including scripted clients.
- A blank single-URL field now means "keep", not "clear"; clearing needs `<field>_clear=1`.
- `scraper_urls` now means "add these"; the list is only edited when `scraper_list_present=1` is sent (the page always sends it). A POST without it leaves the list alone.

### Tests
`LanConfigWriteOnlyUrlsTest` (new), `PinAttemptLimiterTest` (corrupt/unwritable/missing/file store). Existing assertions changed because they encoded the removed mechanism: `corruptStoreIsIgnored` (now fail-closed), `LanConfigUrlDisclosureTest` (placeholder strings -> labels), `BackupRoundTripPreserveTest` apostrophe/skip-list tests and `LanKeyExportConfirmationTest.setupPage_...` (placeholder round-trip -> keep IDs / blank-keeps), `HubE2eIntegrationTest.cleanShellDefaultScrapersEmptyAndLanConfigClearsAddons` (empty `scraper_urls` no longer clears; omitting keep IDs does). Existing `/save` posts in the other suites gained `revision=0`.

## Round U1 — "feel instant" (v8.9.5, versionCode 99)

Not pushed. Gradle run by the CTO.

### Items
1. **TMDB disk cache** — bounded disk cache with TTL + stale-if-error; API key kept out of cache keys.
2. **No blank flashes on tab switch** — the Spatial hero backdrop keeps the last decoded backdrop underneath until the new one has decoded, then fades in over it (no black gap); lazy decks show a 7-card skeleton row (136x204, same gap) instead of a single spinner card; adjacent decks are warmed (item 3) so most switches paint from memory cache.
3. **Prefetch** — `ImagePrefetchScheduler` (pure, unit-tested): bounded in flight (3 backdrops, 8 posters), oldest cancelled on fast scroll, row-level `replace` cancels the stale row. `prefetchBackdrop` now goes through it; new `prefetchPosters` warms the first posters of the next/previous deck at the card's decode geometry (same Coil singleton loader, memory + disk cache). `onWarmHomeItem` also warms the Detail backdrop.
4. **Detail fast first paint** — Detail already seeds title/backdrop/Play from the card meta; the Cast and More Like This sections now hold their slot with a skeleton (same LazyColumn key) until the TMDB payload lands, so there is no whole-page pop-in. The single `append_to_response` call was not split (disk cache from item 1 covers re-opens).
5. **Cast photos** — root cause fixed (Cinemeta `app_extras` photos; `profilePath` was always null).
6. **Startup** — AndroidX SplashScreen; `HubViewModel` built off main.
7. **Search** — top-anchored "No results for …" / empty-state clear of the keyboard.
8. **Version** — 8.9.5 / 99.

### MC emulator checks
- Home → focus the Trending Shows tab: cards show posters at once (or the skeleton), hero backdrop never goes black; title and backdrop settle together.
- Hold RIGHT across a row and across tabs: no stale poster/backdrop pop-in after stopping; no jank regression (gfxinfo p99 ≤ 26 ms).
- Open a lazy deck (genre / streaming tab) on a cold cache: skeleton row, then posters.
- Open Detail from a card: title, backdrop, Play immediately; Cast / More Like This skeleton, then content in place.
- Cold start twice (second is cache-warm): splash, then Home; offline relaunch still paints cached rails.
- Search: empty state and "No results for …" visible above the keyboard.

## Round U1b — single owner for HubViewModel lifetime

**Root cause:** the VM had two owners — `produceState` built it and a later `DisposableEffect` closed it — so cancellation, activity destroy or `onNewIntent` in the gap dropped a finished VM unclosed.

**Design:** new `HubViewModelHolder<T>` (activity-scoped, never-cancelled `SupervisorJob` scope) builds (Default, then Main fallback with `onBuildFailed` logged), publishes via `StateFlow`, and is the only closer. `destroy()` is idempotent and closes exactly once, including a build that lands after destroy. `MainActivity` creates/starts it in `renderIntent` (hub mode only), composition just `collectAsState()`s it, the `DisposableEffect` only nulls `activeHubViewModel` (never closes), and `onDestroy` calls `hubHolder.destroy()`. `renderIntent` clears `pendingStarVoiceIntent` and sets `hubStartupPending` from holder state; the pending-Star replay still fires once when the VM becomes ready. External-player mode stops a surviving hub VM's LAN config server before starting its own.

**Backlog items:** (1) single-owner holder (above); (2) stale `pendingStarVoiceIntent` cleared on re-render; (3) LAN port clash guard in external-player mode; (4) `prefetchPosters` uses `(dp * density).roundToInt()` (same numeric result).

**Tests:** `HubViewModelHolderTest` — destroy while build pending (1 close, current null); destroy after build (1 close); first factory throws → fallback used, `onBuildFailed` once, closes once; repeated destroy / second start / start after destroy → no double close, no rebuild. Not run (Gradle run by the CTO).

## Round U5-P1 — continuity, rewind, "Still watching?" (v8.9.6, versionCode 100)

Not pushed, not committed by the agent, Gradle run by the CTO.

### Items
1. **Same release across episodes** — new `ReleaseContinuity.kt`: `preferSameRelease` is a stable partition that floats streams whose `bingeGroup` (else release group + resolution + source tag) matches the last played release of the show; CAM and explicit-uncached proxies are never promoted; no match / no hint = ranking untouched (so a dead match falls through to normal ranking in `resolveBestCachedStream`). Hint per show persisted as one bounded (24 shows) string in `PlayerPrefs.releaseHints` (not in `WatchProgressStore`), written in `resolveAndLaunch` after a successful resolve (TV only), applied in stage-1 prefetch, `playNextEpisode` and `smartPlay`.
2. **Rewind on resume** — no existing back-up found (no rewind in `planResume`/resume path). `planResume(…, rewindMs)` subtracts on the absolute-position path only, clamped >= 0, skipped when position < 10 s; Trakt percent-only resumes are not rewound. Pref `resumeRewindSec` {Off, 3, 5, 10}, default 3, in Settings > Playback. Engine hand-off / source switch use the live position, so no double rewind.
3. **"Still watching?"** — pure `BingeGuard` (counter lives in `HubViewModel`, so it survives the per-episode overlay re-key). The Up Next countdown asks the guard when it expires; after N unattended auto-advances (pref Off/2/3/5, default 3) the card `StillWatchingCard` replaces auto-play: OK = keep watching, Back / Stop / 60 s idle = exit player. Any remote KeyDown, LAN-remote command or voice launch resets the counter; leaving the player resets it. Not counted/suppressed during Watch Party and END_OF_EPISODE sleep timer.
4. **Sleep timer survives hand-offs** — `SleepTimerClock` (elapsedRealtime deadline) owned by `HubViewModel`.
5. **Hidden titles to the AI recommender** — Taste DNA sent `hiddenTitles = emptyList()`; `HiddenTitles.resolve` now maps hidden keys to titles from progress, watchlist, home rows and the disk home cache. Rows were already filtered by `isMetaHidden`.
6. **Version** — 8.9.6 / 100.

### Tests
`U5ContinuityTest` (sleep clock, release continuity incl. no-match fallback / CAM / uncached / persistence round trip, resume rewind clamps, `BingeGuard` counting/reset/suppression, hidden-title resolution). Not run (Gradle run by the CTO).

### Emulator checks
- Play S1E1 of a show with two releases, pick the lower-ranked one, let it auto-advance: S1E2 uses the same release when available.
- Resume a movie at 12 min: playback starts ~3 s earlier. Resume at 8 s: no rewind.
- Let 3 episodes auto-play untouched: the 4th Up Next shows "Still watching?"; OK continues, Back leaves; pressing any key during an episode restarts the count.
- Set a 30 min sleep timer, press Next Episode / Change Source: the timer keeps counting.
- Hide a title, regenerate Taste DNA: it is not suggested again.

## Round D1 — honest display/audio capability (v8.9.7, versionCode 102)

Not pushed, not committed by the agent, Gradle run by the CTO.

### Changes
1. **`TvProfile`** (new, `hub/data/TvProfile.kt`) — immutable snapshot: HDR types, supported refresh rates (distinct, sorted), current Hz, ALLM, PnP id + manufacture year (API 31+, null-safe), accepted passthrough formats (API 33+ `AudioManager.getDirectProfilesForAttributes`, else HDMI route `AudioDeviceInfo.encodings`), `known`. `TvProfile.current(context)` caches and is invalidated by one process-wide `DisplayListener`; `read()` never throws and returns `UNKNOWN` (no HDR/DV/passthrough). Placeholder luminance is not read.
2. **Unknown display is not Dolby Vision** — `displaySupportsDolbyVision` delegates to `TvProfile` (it returned `true` for a null display).
3. **HDR10-only / HLG-only TVs are no longer shown as HDR10+** — the settings label and the HDR toast come from `TvProfile.hdrLabel`; `detectCurrentDisplayHdr` reads through `TvProfile`. `detectHdrSupport` keeps its HdrMode semantics (existing tests). `StreamRanker.rank/scoreStream` and `fetchAndRank*` take `tvSupportsHdr10Plus` (default false); an HDR10+ stream on a TV without type 4 gets the HDR10 bonus and "HDR10" badge. Callers pass `HubViewModel.effectiveHdr10PlusSupport()`.
4. **MPV passthrough only for accepted formats** — `mpvSpdifList(enabled, accepted)` (`AudioPassthroughPolicy.kt`); empty list uses the PCM `ao` chain. Unknown TV => PCM. Media3 `DefaultAudioSink.Builder(context)` already uses route capabilities; unchanged.
5. **Honest badges** — `formatFrameRateBadge(contentFps, displayHz)` replaces the "23.98p" HUD badge ("23.976 content · TV 60 Hz"; no frame-rate switching code touched). `mpvHdrBadge(gamma, primaries, hdrOutputActive)`: MPV PQ => "HDR→SDR", HLG => "HLG→SDR" (MPV tone-maps today). MPV is still not an HDR surface (`MainActivity` gates on Media3).
6. **Version** — 8.9.7 / 102.
7. **ConnectivityRetry** — also fires from `onCapabilitiesChanged` when `NET_CAPABILITY_VALIDATED`; `onAvailable` fires only if already validated; pure `shouldFireRetry`, shared throttle on `SystemClock.elapsedRealtime`.

### Tests
`TvProfileTest`, `AudioPassthroughPolicyTest`, `PlaybackBadgesTest`, `StreamRankerHdr10PlusTest`, `NetworkSafetyTest` (retry gate). Existing ranking tests that rely on the HDR10+ bonus now pass `tvSupportsHdr10Plus = true`. Not run (Gradle run by the CTO).

### Real-TV adb checks for MC (read-only; Samsung HDR types 2,3,4, AC3+E-AC3, 23.976–60 Hz)
- `adb shell dumpsys display | grep -iE "hdr|supportedModes|DisplayDeviceInfo"` — expect HDR types 2,3,4 and no 1.
- `adb shell dumpsys media.audio_policy | grep -iE "encoding|AC3|EAC3|DTS|TRUEHD"` — HDMI output lists AC3/E-AC3 only.
- `adb shell settings get global encoded_surround_output_enabled_formats`
- `adb logcat -d | grep -E "TvProfile"` — `profile hdr=[2,3,4] ... passthrough=[ac3, eac3]` and, in MPV with passthrough on, `mpv audio-spdif="ac3,eac3"`.
- HUD: 24p content with display mode still 60 Hz shows "23.976 content · TV 60 Hz"; HDR content in MPV shows "HDR→SDR"; Settings > Display HDR Profile · Auto shows "HDR10+" (types include 4).
